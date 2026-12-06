//! mini-rs-api-s3: an S3-compatible server for tests, standard library only. Objects live in memory and in
//! a single append-only text file (see FORMAT.md), shared with the Java version.
//!
//! Supported: ListBuckets, CreateBucket, HeadBucket, DeleteBucket, PutObject (with
//! `If-None-Match: *` and `If-Match`), GetObject, HeadObject, DeleteObject, ListObjectsV2/V1
//! (prefix, delimiter, start-after, continuation, encoding-type=url). Path-style and
//! `bucket.localhost` virtual-host addressing; aws-chunked uploads. Signatures are not checked:
//! never expose it beyond localhost.
//!
//! ```text
//! mini-rs-api-s3 --addr 127.0.0.1:3200 --file mini-s3.db
//! ```

use std::collections::{BTreeMap, BTreeSet};
use std::fs::{self, File, OpenOptions};
use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{SystemTime, UNIX_EPOCH};

const XMLNS: &str = "http://s3.amazonaws.com/doc/2006-03-01/";
const MAX_BODY: usize = 256 * 1024 * 1024;

/// Where and how a server runs: `file: None` keeps everything in memory.
pub struct Config {
    pub addr: String,
    pub file: Option<PathBuf>,
    pub fsync: bool,
}

/// A bound server: `local_addr` is known before `run`, so tests can bind port 0.
pub struct Server {
    listener: TcpListener,
    store: Arc<Mutex<Store>>,
}

impl Server {
    pub fn bind(config: &Config) -> io::Result<Server> {
        let store = Store::open(config.file.as_deref(), config.fsync)?;
        let listener = TcpListener::bind(&config.addr)?;
        Ok(Server { listener, store: Arc::new(Mutex::new(store)) })
    }

    pub fn local_addr(&self) -> io::Result<std::net::SocketAddr> {
        self.listener.local_addr()
    }

    /// Serves forever, one thread per connection.
    pub fn run(self) {
        for stream in self.listener.incoming().flatten() {
            let store = Arc::clone(&self.store);
            thread::spawn(move || {
                let _ = serve(stream, &store);
            });
        }
    }
}

// ------------------------------------------------------------------ HTTP

struct Request {
    method: String,
    path: String,
    query: BTreeMap<String, String>,
    headers: Vec<(String, String)>,
    body: Vec<u8>,
}

impl Request {
    fn header(&self, name: &str) -> Option<&str> {
        self.headers.iter().find(|(n, _)| n.eq_ignore_ascii_case(name)).map(|(_, v)| v.as_str())
    }
}

struct Response {
    status: u16,
    headers: Vec<(String, String)>,
    body: Vec<u8>,
}

impl Response {
    fn empty(status: u16) -> Self {
        Response { status, headers: Vec::new(), body: Vec::new() }
    }

    fn xml(status: u16, xml: String) -> Self {
        Response { status, headers: vec![("Content-Type".into(), "application/xml".into())], body: xml.into_bytes() }
    }

    fn error(status: u16, code: &str, message: &str, resource: &str) -> Self {
        Response::xml(
            status,
            format!(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>{code}</Code><Message>{}</Message><Resource>{}</Resource><RequestId>{}</RequestId></Error>",
                escape(message),
                escape(resource),
                request_id()
            ),
        )
    }

    fn header(mut self, name: &str, value: String) -> Self {
        self.headers.push((name.to_string(), value));
        self
    }
}

/// One connection, many requests (keep-alive), until the client closes it.
fn serve(stream: TcpStream, store: &Mutex<Store>) -> io::Result<()> {
    let mut writer = stream.try_clone()?;
    let mut reader = BufReader::new(stream);
    loop {
        let request = match read_request(&mut reader, &mut writer)? {
            Some(request) => request,
            None => return Ok(()),
        };
        let close = request.header("Connection").is_some_and(|v| v.eq_ignore_ascii_case("close"));
        let head = request.method == "HEAD";
        let response = route(&request, store);
        write_response(&mut writer, response, head)?;
        if close {
            return Ok(());
        }
    }
}

fn read_request(reader: &mut BufReader<TcpStream>, writer: &mut TcpStream) -> io::Result<Option<Request>> {
    let mut line = String::new();
    if reader.read_line(&mut line)? == 0 {
        return Ok(None);
    }
    let mut parts = line.split_whitespace();
    let (Some(method), Some(target)) = (parts.next(), parts.next()) else {
        return Ok(None);
    };
    let method = method.to_string();
    let (raw_path, raw_query) = target.split_once('?').unwrap_or((target, ""));
    let path = raw_path.to_string();
    let query = parse_query(raw_query);
    let mut headers = Vec::new();
    loop {
        let mut header = String::new();
        if reader.read_line(&mut header)? == 0 {
            return Ok(None);
        }
        let header = header.trim_end_matches(['\r', '\n']);
        if header.is_empty() {
            break;
        }
        if let Some((name, value)) = header.split_once(':') {
            headers.push((name.trim().to_string(), value.trim().to_string()));
        }
    }
    let find = |name: &str| headers.iter().find(|(n, _): &&(String, String)| n.eq_ignore_ascii_case(name)).map(|(_, v)| v.clone());
    if find("Expect").is_some_and(|v| v.eq_ignore_ascii_case("100-continue")) {
        writer.write_all(b"HTTP/1.1 100 Continue\r\n\r\n")?;
        writer.flush()?;
    }
    let mut body = Vec::new();
    if find("Transfer-Encoding").is_some_and(|v| v.to_ascii_lowercase().contains("chunked")) {
        loop {
            let mut size_line = String::new();
            reader.read_line(&mut size_line)?;
            let size = usize::from_str_radix(size_line.trim().split(';').next().unwrap_or("0"), 16)
                .map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "bad chunk size"))?;
            if size == 0 {
                loop {
                    let mut trailer = String::new();
                    if reader.read_line(&mut trailer)? == 0 || trailer.trim().is_empty() {
                        break;
                    }
                }
                break;
            }
            if body.len() + size > MAX_BODY {
                return Err(io::Error::new(io::ErrorKind::InvalidData, "body too large"));
            }
            let start = body.len();
            body.resize(start + size, 0);
            reader.read_exact(&mut body[start..])?;
            let mut crlf = [0u8; 2];
            reader.read_exact(&mut crlf)?;
        }
    } else if let Some(length) = find("Content-Length").and_then(|v| v.parse::<usize>().ok()) {
        if length > MAX_BODY {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "body too large"));
        }
        body.resize(length, 0);
        reader.read_exact(&mut body)?;
    }
    let streaming = find("x-amz-content-sha256").is_some_and(|v| v.starts_with("STREAMING-"))
        || find("Content-Encoding").is_some_and(|v| v.contains("aws-chunked"));
    if streaming {
        body = aws_chunked(&body).ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "malformed aws-chunked body"))?;
    }
    Ok(Some(Request { method, path, query, headers, body }))
}

fn write_response(writer: &mut TcpStream, response: Response, head: bool) -> io::Result<()> {
    let mut out = format!("HTTP/1.1 {} {}\r\n", response.status, reason(response.status));
    out.push_str(&format!("Date: {}\r\nServer: mini-s3\r\nx-amz-request-id: {}\r\n", http_date(now_millis()), request_id()));
    let mut has_length = false;
    for (name, value) in &response.headers {
        has_length |= name.eq_ignore_ascii_case("Content-Length");
        out.push_str(&format!("{name}: {value}\r\n"));
    }
    if !has_length && response.status != 204 && response.status != 304 {
        out.push_str(&format!("Content-Length: {}\r\n", response.body.len()));
    }
    out.push_str("\r\n");
    writer.write_all(out.as_bytes())?;
    if !head && response.status != 204 && response.status != 304 {
        writer.write_all(&response.body)?;
    }
    writer.flush()
}

fn reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        204 => "No Content",
        304 => "Not Modified",
        400 => "Bad Request",
        404 => "Not Found",
        405 => "Method Not Allowed",
        409 => "Conflict",
        412 => "Precondition Failed",
        500 => "Internal Server Error",
        501 => "Not Implemented",
        _ => "Unknown",
    }
}

fn route(request: &Request, store: &Mutex<Store>) -> Response {
    if request.method == "GET" && request.path == "/health" && request.query.is_empty() {
        return Response { status: 200, headers: vec![("Content-Type".into(), "application/json".into())], body: br#"{"status":"ok"}"#.to_vec() };
    }
    let (bucket, key) = match virtual_host_bucket(request.header("Host")) {
        Some(bucket) => (Some(bucket), (request.path.len() > 1).then(|| decode(&request.path[1..]))),
        None => {
            let rest = request.path.strip_prefix('/').unwrap_or(&request.path);
            match rest.split_once('/') {
                None if rest.is_empty() => (None, None),
                None => (Some(decode(rest)), None),
                Some((bucket, "")) => (Some(decode(bucket)), None),
                Some((bucket, key)) => (Some(decode(bucket)), Some(decode(key))),
            }
        }
    };
    let mut store = match store.lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    };
    let Some(bucket) = bucket else {
        return if request.method == "GET" { list_buckets(&store) } else { Response::error(405, "MethodNotAllowed", "Unsupported method", &request.path) };
    };
    let result = match key {
        None => match request.method.as_str() {
            "PUT" => store.create_bucket(&bucket).map(|_| Response::empty(200).header("Location", format!("/{bucket}"))),
            "HEAD" => Ok(if store.buckets.contains_key(&bucket) {
                Response::empty(200)
            } else {
                Response::error(404, "NoSuchBucket", "The specified bucket does not exist", &bucket)
            }),
            "DELETE" => store.delete_bucket(&bucket).map(|deleted| {
                if deleted { Response::empty(204) } else { Response::error(409, "BucketNotEmpty", "The bucket you tried to delete is not empty", &bucket) }
            }),
            "GET" => Ok(list(&store, &bucket, &request.query)),
            _ => Ok(Response::error(501, "NotImplemented", "Not implemented in mini-s3", &request.path)),
        },
        Some(key) => {
            let resource = format!("/{bucket}/{key}");
            match request.method.as_str() {
                "PUT" if request.header("x-amz-copy-source").is_some() => {
                    Ok(Response::error(501, "NotImplemented", "CopyObject is not implemented in mini-s3", &request.path))
                }
                "PUT" => {
                    let content_type = request.header("Content-Type").unwrap_or("application/octet-stream").to_string();
                    store
                        .put(&bucket, &key, request.body.clone(), content_type, request.header("If-None-Match"), request.header("If-Match"))
                        .map(|stored| match stored {
                            Some(etag) => Response::empty(200).header("ETag", format!("\"{etag}\"")),
                            None => Response::error(412, "PreconditionFailed", "At least one of the pre-conditions you specified did not hold", &resource),
                        })
                }
                "GET" | "HEAD" => Ok(match store.get(&bucket, &key) {
                    None => Response::error(404, "NoSuchKey", "The specified key does not exist.", &resource),
                    Some(object) => {
                        let etag = format!("\"{}\"", object.etag);
                        let not_modified = request.header("If-None-Match").is_some_and(|v| v == etag || v == "*");
                        let mut response = if not_modified {
                            Response::empty(304)
                        } else {
                            Response { status: 200, headers: Vec::new(), body: object.body.clone() }
                        };
                        if request.method == "HEAD" {
                            response.headers.push(("Content-Length".into(), object.body.len().to_string()));
                        }
                        response
                            .header("ETag", etag)
                            .header("Last-Modified", http_date(object.last_modified))
                            .header("Content-Type", object.content_type.clone())
                            .header("Accept-Ranges", "bytes".into())
                    }
                }),
                "DELETE" => store.delete(&bucket, &key).map(|_| Response::empty(204)),
                _ => Ok(Response::error(501, "NotImplemented", "Not implemented in mini-s3", &request.path)),
            }
        }
    };
    result.unwrap_or_else(|e| Response::error(500, "InternalError", &e.to_string(), &request.path))
}

/// `my-bucket.localhost:9000` addresses the bucket `my-bucket`.
fn virtual_host_bucket(host: Option<&str>) -> Option<String> {
    let host = host?.to_ascii_lowercase();
    let name = match host.rsplit_once(':') {
        Some((name, port)) if !host.ends_with(']') && port.chars().all(|c| c.is_ascii_digit()) => name.to_string(),
        _ => host,
    };
    name.strip_suffix(".localhost").map(str::to_string)
}

fn list_buckets(store: &Store) -> Response {
    let mut xml = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListAllMyBucketsResult xmlns=\"{XMLNS}\"><Owner><ID>mini</ID><DisplayName>mini</DisplayName></Owner><Buckets>"
    );
    for bucket in store.buckets.keys() {
        xml.push_str(&format!("<Bucket><Name>{}</Name><CreationDate>{}</CreationDate></Bucket>", escape(bucket), iso_date(0)));
    }
    xml.push_str("</Buckets></ListAllMyBucketsResult>");
    Response::xml(200, xml)
}

fn list(store: &Store, bucket: &str, query: &BTreeMap<String, String>) -> Response {
    let v2 = query.get("list-type").is_some_and(|v| v == "2");
    let prefix = query.get("prefix").cloned().unwrap_or_default();
    let delimiter = query.get("delimiter").filter(|d| !d.is_empty()).cloned();
    let max_keys = query.get("max-keys").and_then(|v| v.parse::<usize>().ok()).unwrap_or(1000).min(1000);
    let url = query.get("encoding-type").is_some_and(|v| v == "url");
    let token = query.get("continuation-token").cloned();
    let after = if v2 {
        match &token {
            Some(token) => base64_decode_url(token).and_then(|b| String::from_utf8(b).ok()),
            None => query.get("start-after").cloned(),
        }
    } else {
        query.get("marker").cloned()
    };
    let enc = |value: &str| if url { encode(value) } else { value.to_string() };

    let mut contents: Vec<(&String, &Obj)> = Vec::new();
    let mut prefixes: BTreeSet<String> = BTreeSet::new();
    let mut truncated = false;
    let mut last = String::new();
    if let Some(objects) = store.buckets.get(bucket) {
        for (key, object) in objects.range(prefix.clone()..) {
            if !key.starts_with(&prefix) {
                break;
            }
            if after.as_ref().is_some_and(|a| key.as_str() <= a.as_str()) {
                continue;
            }
            let common = delimiter.as_ref().and_then(|d| key[prefix.len()..].find(d.as_str()).map(|at| key[..prefix.len() + at + d.len()].to_string()));
            if common.as_ref().is_some_and(|c| prefixes.contains(c)) {
                continue;
            }
            if contents.len() + prefixes.len() >= max_keys {
                truncated = true;
                break;
            }
            match common {
                Some(common) => {
                    last = common.clone();
                    prefixes.insert(common);
                }
                None => {
                    last = key.clone();
                    contents.push((key, object));
                }
            }
        }
    }

    let mut xml = format!("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListBucketResult xmlns=\"{XMLNS}\">");
    xml.push_str(&format!("<Name>{}</Name><Prefix>{}</Prefix>", escape(bucket), escape(&enc(&prefix))));
    if let Some(delimiter) = &delimiter {
        xml.push_str(&format!("<Delimiter>{}</Delimiter>", escape(&enc(delimiter))));
    }
    xml.push_str(&format!("<MaxKeys>{max_keys}</MaxKeys>"));
    if url {
        xml.push_str("<EncodingType>url</EncodingType>");
    }
    xml.push_str(&format!("<IsTruncated>{truncated}</IsTruncated>"));
    if v2 {
        xml.push_str(&format!("<KeyCount>{}</KeyCount>", contents.len() + prefixes.len()));
        if let Some(token) = &token {
            xml.push_str(&format!("<ContinuationToken>{}</ContinuationToken>", escape(token)));
        }
        if let Some(start_after) = query.get("start-after") {
            xml.push_str(&format!("<StartAfter>{}</StartAfter>", escape(&enc(start_after))));
        }
        if truncated {
            xml.push_str(&format!("<NextContinuationToken>{}</NextContinuationToken>", base64_encode_url(last.as_bytes())));
        }
    } else {
        xml.push_str(&format!("<Marker>{}</Marker>", escape(after.as_deref().unwrap_or(""))));
        if truncated {
            xml.push_str(&format!("<NextMarker>{}</NextMarker>", escape(&enc(&last))));
        }
    }
    for (key, object) in contents {
        xml.push_str(&format!(
            "<Contents><Key>{}</Key><LastModified>{}</LastModified><ETag>&quot;{}&quot;</ETag><Size>{}</Size><StorageClass>STANDARD</StorageClass></Contents>",
            escape(&enc(key)),
            iso_date(object.last_modified),
            object.etag,
            object.body.len()
        ));
    }
    for common in prefixes {
        xml.push_str(&format!("<CommonPrefixes><Prefix>{}</Prefix></CommonPrefixes>", escape(&enc(&common))));
    }
    xml.push_str("</ListBucketResult>");
    Response::xml(200, xml)
}

/// Decodes the aws-chunked framing SDKs use for streaming uploads and trailing checksums.
fn aws_chunked(raw: &[u8]) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(raw.len());
    let mut at = 0;
    while at < raw.len() {
        let end = at + raw[at..].windows(2).position(|w| w == b"\r\n")?;
        let line = std::str::from_utf8(&raw[at..end]).ok()?;
        let size = usize::from_str_radix(line.split(';').next()?.trim(), 16).ok()?;
        at = end + 2;
        if size == 0 {
            break; // trailers (checksums) follow; the SDK already verified what it sent
        }
        out.extend_from_slice(raw.get(at..at + size)?);
        at += size + 2;
    }
    Some(out)
}

fn parse_query(raw: &str) -> BTreeMap<String, String> {
    raw.split('&')
        .filter(|pair| !pair.is_empty())
        .map(|pair| {
            let (name, value) = pair.split_once('=').unwrap_or((pair, ""));
            (decode(&name.replace('+', " ")), decode(&value.replace('+', " ")))
        })
        .collect()
}

fn request_id() -> String {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let seed = now_millis() ^ COUNTER.fetch_add(0x9E37_79B9_7F4A_7C15, Ordering::Relaxed);
    format!("{:016X}", seed.wrapping_mul(0x2545_F491_4F6C_DD1D))
}

// ------------------------------------------------------------------ encodings

fn escape(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for c in value.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            c if (c as u32) < 0x20 && c != '\t' && c != '\n' && c != '\r' => out.push_str(&format!("&#{};", c as u32)),
            c => out.push(c),
        }
    }
    out
}

/// RFC 3986 percent-encoding keeping `A-Z a-z 0-9 - . _ ~ /`: used in the file and for encoding-type=url.
fn encode(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for &b in value.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'.' | b'_' | b'~' | b'/') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

fn decode(value: &str) -> String {
    let bytes = value.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        let hex = |b: u8| (b as char).to_digit(16);
        if let (true, Some(h), Some(l)) = (bytes[i] == b'%' && i + 2 < bytes.len(), bytes.get(i + 1).and_then(|&b| hex(b)), bytes.get(i + 2).and_then(|&b| hex(b))) {
            out.push((h * 16 + l) as u8);
            i += 3;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

const BASE64: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
const BASE64_URL: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

fn base64_with(data: &[u8], alphabet: &[u8; 64], pad: bool) -> String {
    let mut out = String::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let n = (chunk[0] as u32) << 16 | (*chunk.get(1).unwrap_or(&0) as u32) << 8 | *chunk.get(2).unwrap_or(&0) as u32;
        let symbols = chunk.len() + 1;
        for i in 0..4 {
            if i < symbols {
                out.push(alphabet[(n >> (18 - 6 * i) & 63) as usize] as char);
            } else if pad {
                out.push('=');
            }
        }
    }
    out
}

fn base64_encode(data: &[u8]) -> String {
    base64_with(data, BASE64, true)
}

fn base64_encode_url(data: &[u8]) -> String {
    base64_with(data, BASE64_URL, false)
}

fn base64_decode_with(text: &str, alphabet: &[u8; 64]) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(text.len() * 3 / 4);
    let (mut buffer, mut bits) = (0u32, 0);
    for c in text.bytes().filter(|&c| c != b'=') {
        let value = alphabet.iter().position(|&a| a == c)? as u32;
        buffer = buffer << 6 | value;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((buffer >> bits) as u8);
            buffer &= (1 << bits) - 1;
        }
    }
    Some(out)
}

fn base64_decode(text: &str) -> Option<Vec<u8>> {
    base64_decode_with(text, BASE64)
}

fn base64_decode_url(text: &str) -> Option<Vec<u8>> {
    base64_decode_with(text, BASE64_URL)
}

/// MD5 (RFC 1321), for S3-compatible ETags.
fn md5_hex(data: &[u8]) -> String {
    const S: [u32; 64] = [
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16,
        23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    ];
    let k: Vec<u32> = (0..64).map(|i| ((i as f64 + 1.0).sin().abs() * 4_294_967_296.0) as u32).collect();
    let (mut a0, mut b0, mut c0, mut d0) = (0x6745_2301u32, 0xefcd_ab89u32, 0x98ba_dcfeu32, 0x1032_5476u32);
    let mut message = data.to_vec();
    let bit_len = (data.len() as u64).wrapping_mul(8);
    message.push(0x80);
    while message.len() % 64 != 56 {
        message.push(0);
    }
    message.extend_from_slice(&bit_len.to_le_bytes());
    for block in message.chunks(64) {
        let m: Vec<u32> = block.chunks(4).map(|w| u32::from_le_bytes([w[0], w[1], w[2], w[3]])).collect();
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (f, g) = match i / 16 {
                0 => ((b & c) | (!b & d), i),
                1 => ((d & b) | (!d & c), (5 * i + 1) % 16),
                2 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | !d), (7 * i) % 16),
            };
            let f = f.wrapping_add(a).wrapping_add(k[i]).wrapping_add(m[g]);
            a = d;
            d = c;
            c = b;
            b = b.wrapping_add(f.rotate_left(S[i]));
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }
    [a0, b0, c0, d0].iter().flat_map(|v| v.to_le_bytes()).map(|b| format!("{b:02x}")).collect()
}

fn now_millis() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

/// Proleptic Gregorian date from days since 1970-01-01 (Howard Hinnant's algorithm).
fn civil(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let month = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (yoe + era * 400 + i64::from(month <= 2), month, day)
}

fn parts(millis: u64) -> (i64, u32, u32, u64, u64, u64, u64, i64) {
    let seconds = (millis / 1000) as i64;
    let days = seconds.div_euclid(86_400);
    let rem = seconds.rem_euclid(86_400) as u64;
    let (y, m, d) = civil(days);
    (y, m, d, rem / 3600, rem % 3600 / 60, rem % 60, millis % 1000, days)
}

fn http_date(millis: u64) -> String {
    const DAYS: [&str; 7] = ["Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed"];
    const MONTHS: [&str; 12] = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
    let (y, m, d, hh, mm, ss, _, days) = parts(millis);
    format!("{}, {d:02} {} {y} {hh:02}:{mm:02}:{ss:02} GMT", DAYS[days.rem_euclid(7) as usize], MONTHS[m as usize - 1])
}

fn iso_date(millis: u64) -> String {
    let (y, m, d, hh, mm, ss, ms, _) = parts(millis);
    format!("{y:04}-{m:02}-{d:02}T{hh:02}:{mm:02}:{ss:02}.{ms:03}Z")
}

// ------------------------------------------------------------------ storage

struct Obj {
    body: Vec<u8>,
    content_type: String,
    etag: String,
    last_modified: u64,
}

/// In-memory buckets backed by the append-only file; callers hold the mutex, so a precondition check
/// and its write are atomic, as on S3.
struct Store {
    buckets: BTreeMap<String, BTreeMap<String, Obj>>,
    out: Option<File>,
    fsync: bool,
}

impl Store {
    fn open(file: Option<&Path>, fsync: bool) -> io::Result<Store> {
        let mut store = Store { buckets: BTreeMap::new(), out: None, fsync };
        let Some(path) = file else {
            return Ok(store);
        };
        let mut lines = 0usize;
        let mut partial = false;
        if path.exists() {
            let data = fs::read(path)?;
            let complete = data.iter().rposition(|&b| b == b'\n').map_or(0, |i| i + 1);
            partial = complete != data.len();
            let text = String::from_utf8_lossy(&data[..complete]);
            for row in text.split('\n').filter(|row| !row.is_empty()) {
                lines += 1;
                if lines == 1 {
                    if row != "MINI-S3 1" {
                        return Err(io::Error::new(io::ErrorKind::InvalidData, format!("{} is not a mini-s3 file", path.display())));
                    }
                    continue;
                }
                store.replay(row)?;
            }
        }
        let live = store.buckets.len() + store.buckets.values().map(BTreeMap::len).sum::<usize>();
        if lines == 0 || partial || lines - 1 > 2 * live.max(1) {
            store.compact(path)?;
        }
        store.out = Some(OpenOptions::new().append(true).open(path)?);
        Ok(store)
    }

    fn replay(&mut self, row: &str) -> io::Result<()> {
        let f: Vec<&str> = row.split('\t').collect();
        let bad = || io::Error::new(io::ErrorKind::InvalidData, format!("bad record: {row}"));
        match (f[0], f.len()) {
            ("B", 2) => {
                self.buckets.entry(decode(f[1])).or_default();
            }
            ("P", 7) => {
                let object = Obj {
                    body: base64_decode(f[6]).ok_or_else(bad)?,
                    content_type: decode(f[3]),
                    etag: f[4].to_string(),
                    last_modified: f[5].parse().map_err(|_| bad())?,
                };
                self.buckets.entry(decode(f[1])).or_default().insert(decode(f[2]), object);
            }
            ("D", 3) => {
                if let Some(objects) = self.buckets.get_mut(&decode(f[1])) {
                    objects.remove(&decode(f[2]));
                }
            }
            ("X", 2) => {
                self.buckets.remove(&decode(f[1]));
            }
            _ => return Err(bad()),
        }
        Ok(())
    }

    /// Rewrites the file with live records only, atomically.
    fn compact(&self, path: &Path) -> io::Result<()> {
        let mut text = String::from("MINI-S3 1\n");
        for (bucket, objects) in &self.buckets {
            text.push_str(&format!("B\t{}\n", encode(bucket)));
            for (key, object) in objects {
                text.push_str(&put_record(bucket, key, object));
            }
        }
        if let Some(parent) = path.parent().filter(|p| !p.as_os_str().is_empty()) {
            fs::create_dir_all(parent)?;
        }
        let mut temp = path.as_os_str().to_owned();
        temp.push(".tmp");
        fs::write(&temp, text)?;
        fs::rename(&temp, path)
    }

    fn append(&mut self, record: &str) -> io::Result<()> {
        if let Some(out) = self.out.as_mut() {
            out.write_all(record.as_bytes())?;
            out.flush()?;
            if self.fsync {
                out.sync_data()?;
            }
        }
        Ok(())
    }

    fn create_bucket(&mut self, bucket: &str) -> io::Result<()> {
        if !self.buckets.contains_key(bucket) {
            self.buckets.insert(bucket.to_string(), BTreeMap::new());
            self.append(&format!("B\t{}\n", encode(bucket)))?;
        }
        Ok(())
    }

    fn delete_bucket(&mut self, bucket: &str) -> io::Result<bool> {
        match self.buckets.get(bucket) {
            None => Ok(true),
            Some(objects) if !objects.is_empty() => Ok(false),
            Some(_) => {
                self.buckets.remove(bucket);
                self.append(&format!("X\t{}\n", encode(bucket)))?;
                Ok(true)
            }
        }
    }

    /// `Ok(None)` when a precondition fails.
    fn put(&mut self, bucket: &str, key: &str, body: Vec<u8>, content_type: String, if_none_match: Option<&str>, if_match: Option<&str>) -> io::Result<Option<String>> {
        let current = self.buckets.get(bucket).and_then(|objects| objects.get(key));
        if if_none_match.is_some_and(|v| v.trim() == "*") && current.is_some() {
            return Ok(None);
        }
        if let Some(expected) = if_match.map(str::trim) {
            let matches = current.is_some_and(|c| expected == "*" || expected == c.etag || expected == format!("\"{}\"", c.etag));
            if !matches {
                return Ok(None);
            }
        }
        if !self.buckets.contains_key(bucket) {
            self.create_bucket(bucket)?;
        }
        let object = Obj { etag: md5_hex(&body), body, content_type, last_modified: now_millis() };
        let record = put_record(bucket, key, &object);
        let etag = object.etag.clone();
        self.buckets.get_mut(bucket).expect("bucket exists").insert(key.to_string(), object);
        self.append(&record)?;
        Ok(Some(etag))
    }

    fn get(&self, bucket: &str, key: &str) -> Option<&Obj> {
        self.buckets.get(bucket)?.get(key)
    }

    fn delete(&mut self, bucket: &str, key: &str) -> io::Result<()> {
        if self.buckets.get_mut(bucket).and_then(|objects| objects.remove(key)).is_some() {
            self.append(&format!("D\t{}\t{}\n", encode(bucket), encode(key)))?;
        }
        Ok(())
    }
}

fn put_record(bucket: &str, key: &str, object: &Obj) -> String {
    format!(
        "P\t{}\t{}\t{}\t{}\t{}\t{}\n",
        encode(bucket),
        encode(key),
        encode(&object.content_type),
        object.etag,
        object.last_modified,
        base64_encode(&object.body)
    )
}

#[cfg(test)]
mod http_tests;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn md5_matches_rfc_1321_vectors() {
        assert_eq!(md5_hex(b""), "d41d8cd98f00b204e9800998ecf8427e");
        assert_eq!(md5_hex(b"abc"), "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(md5_hex(b"The quick brown fox jumps over the lazy dog"), "9e107d9d372bb6826bd81d3542a419d6");
        assert_eq!(md5_hex(&[b'a'; 1000]), "cabe45dcc9ae5b66ba86600cca6b8ba8");
    }

    #[test]
    fn base64_round_trips() {
        for data in [&b""[..], b"f", b"fo", b"foo", b"foob", b"fooba", b"foobar", &[0, 255, 128, 7]] {
            assert_eq!(base64_decode(&base64_encode(data)).unwrap(), data);
            assert_eq!(base64_decode_url(&base64_encode_url(data)).unwrap(), data);
        }
        assert_eq!(base64_encode(b"foobar"), "Zm9vYmFy");
        assert_eq!(base64_encode(b"fo"), "Zm8=");
    }

    #[test]
    fn percent_encoding_is_reversible_and_matches_the_java_version() {
        assert_eq!(encode("a b/ç\t%"), "a%20b/%C3%A7%09%25");
        assert_eq!(decode("a%20b/%C3%A7%09%25"), "a b/ç\t%");
        assert_eq!(decode("100%"), "100%");
    }

    #[test]
    fn dates_are_formatted_in_utc() {
        assert_eq!(http_date(0), "Thu, 01 Jan 1970 00:00:00 GMT");
        assert_eq!(iso_date(1_791_955_582_882), "2026-10-14T05:26:22.882Z");
        assert_eq!(http_date(1_791_955_582_882), "Wed, 14 Oct 2026 05:26:22 GMT");
    }

    #[test]
    fn aws_chunked_bodies_are_decoded() {
        let raw = b"5;chunk-signature=abc\r\nhello\r\n6;chunk-signature=def\r\n world\r\n0;chunk-signature=ghi\r\nx-amz-checksum-crc32:AAAA\r\n\r\n";
        assert_eq!(aws_chunked(raw).unwrap(), b"hello world");
    }
}
