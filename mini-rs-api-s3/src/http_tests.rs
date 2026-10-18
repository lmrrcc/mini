//! Talks raw HTTP to a real server on a free port: what an S3 client sends, without an SDK.

use super::{Config, Server};
use std::io::{Read, Write};
use std::net::TcpStream;
use std::path::PathBuf;
use std::thread;

fn start(file: Option<PathBuf>) -> String {
    let server = Server::bind(&Config { addr: "127.0.0.1:0".into(), file, fsync: false }).expect("bind");
    let addr = server.local_addr().expect("addr").to_string();
    thread::spawn(move || server.run());
    addr
}

fn request(addr: &str, method: &str, path: &str, headers: &[(&str, &str)], body: &[u8]) -> (u16, String, Vec<u8>) {
    let mut stream = TcpStream::connect(addr).expect("connect");
    let mut head = format!("{method} {path} HTTP/1.1\r\nHost: {addr}\r\nConnection: close\r\nContent-Length: {}\r\n", body.len());
    for (name, value) in headers {
        head.push_str(&format!("{name}: {value}\r\n"));
    }
    head.push_str("\r\n");
    stream.write_all(head.as_bytes()).unwrap();
    stream.write_all(body).unwrap();
    let mut raw = Vec::new();
    stream.read_to_end(&mut raw).unwrap();
    let split = raw.windows(4).position(|w| w == b"\r\n\r\n").expect("headers") + 4;
    let headers = String::from_utf8_lossy(&raw[..split]).into_owned();
    let status = headers[9..12].parse().unwrap();
    (status, headers, raw[split..].to_vec())
}

#[test]
fn objects_round_trip_and_conditional_writes_refuse_overwrites() {
    let addr = start(None);
    let (status, headers, _) = request(&addr, "PUT", "/jug/events/log/000000000001.json", &[("Content-Type", "application/json"), ("If-None-Match", "*")], b"{\"seq\":1}");
    assert_eq!(status, 200);
    assert!(headers.contains("ETag: \""), "{headers}");
    let (status, _, body) = request(&addr, "PUT", "/jug/events/log/000000000001.json", &[("If-None-Match", "*")], b"{\"seq\":\"stale\"}");
    assert_eq!(status, 412);
    assert!(String::from_utf8_lossy(&body).contains("<Code>PreconditionFailed</Code>"));
    let (status, headers, body) = request(&addr, "GET", "/jug/events/log/000000000001.json", &[], b"");
    assert_eq!(status, 200);
    assert_eq!(body, b"{\"seq\":1}");
    assert!(headers.contains("Content-Type: application/json"));
    assert_eq!(request(&addr, "GET", "/jug/missing", &[], b"").0, 404);
    assert_eq!(request(&addr, "DELETE", "/jug/events/log/000000000001.json", &[], b"").0, 204);
    assert_eq!(request(&addr, "GET", "/jug/events/log/000000000001.json", &[], b"").0, 404);
}

#[test]
fn lists_with_prefix_delimiter_and_pagination() {
    let addr = start(None);
    for key in ["a/1", "a/2", "a/3", "b/1", "c"] {
        request(&addr, "PUT", &format!("/bucket/{key}"), &[], key.as_bytes());
    }
    let (_, _, body) = request(&addr, "GET", "/bucket?list-type=2&delimiter=%2F", &[], b"");
    let xml = String::from_utf8(body).unwrap();
    assert!(xml.contains("<CommonPrefixes><Prefix>a/</Prefix></CommonPrefixes>") && xml.contains("<Key>c</Key>"), "{xml}");
    let (_, _, body) = request(&addr, "GET", "/bucket?list-type=2&prefix=a%2F&max-keys=2", &[], b"");
    let xml = String::from_utf8(body).unwrap();
    assert!(xml.contains("<IsTruncated>true</IsTruncated>") && xml.contains("<Key>a/2</Key>") && !xml.contains("<Key>a/3</Key>"), "{xml}");
    let token = xml.split("<NextContinuationToken>").nth(1).unwrap().split('<').next().unwrap().to_string();
    let (_, _, body) = request(&addr, "GET", &format!("/bucket?list-type=2&prefix=a%2F&continuation-token={token}"), &[], b"");
    let xml = String::from_utf8(body).unwrap();
    assert!(xml.contains("<Key>a/3</Key>") && !xml.contains("<Key>a/1</Key>"), "{xml}");
}

#[test]
fn aws_chunked_uploads_are_stored_decoded() {
    let addr = start(None);
    let body = b"5;chunk-signature=x\r\nhello\r\n0;chunk-signature=y\r\nx-amz-checksum-crc32:NhCmhg==\r\n\r\n";
    let headers = [("x-amz-content-sha256", "STREAMING-UNSIGNED-PAYLOAD-TRAILER"), ("Content-Encoding", "aws-chunked")];
    assert_eq!(request(&addr, "PUT", "/b/k", &headers, body).0, 200);
    assert_eq!(request(&addr, "GET", "/b/k", &[], b"").2, b"hello");
}

#[test]
fn the_file_survives_a_restart() {
    let dir = std::env::temp_dir().join(format!("mini-rs-api-s3-{}", std::process::id()));
    let file = dir.join("data.db");
    let _ = std::fs::remove_dir_all(&dir);
    let addr = start(Some(file.clone()));
    request(&addr, "PUT", "/jug/a%20b%09c", &[("Content-Type", "text/plain; charset=utf-8")], "ciao è".as_bytes());
    request(&addr, "PUT", "/jug/gone", &[], b"x");
    request(&addr, "DELETE", "/jug/gone", &[], b"");
    let text = std::fs::read_to_string(&file).unwrap();
    assert!(text.starts_with("MINI-S3 1\n") && text.contains("P\tjug\ta%20b%09c\ttext/plain%3B%20charset%3Dutf-8\t"), "{text}");

    let again = start(Some(file));
    let (status, headers, body) = request(&again, "GET", "/jug/a%20b%09c", &[], b"");
    assert_eq!(status, 200);
    assert_eq!(body, "ciao è".as_bytes());
    assert!(headers.contains("text/plain; charset=utf-8"));
    assert_eq!(request(&again, "GET", "/jug/gone", &[], b"").0, 404);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn health_answers_for_cherry_test() {
    let addr = start(None);
    let (status, _, body) = request(&addr, "GET", "/health", &[], b"");
    assert_eq!(status, 200);
    assert_eq!(body, br#"{"status":"ok"}"#);
}
