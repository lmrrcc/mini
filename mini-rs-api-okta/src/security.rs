use axum::{
    body::Body,
    http::{header, HeaderName, HeaderValue, Request},
    middleware::Next,
    response::Response,
};

#[derive(Clone, Copy, Debug)]
pub struct SecurityHeadersConfig {
    pub strict_transport_security: bool,
}

impl SecurityHeadersConfig {
    pub fn from_env() -> Self {
        let strict_transport_security = std::env::var("HTTPS")
            .map(|value| value == "1" || value.eq_ignore_ascii_case("true"))
            .unwrap_or(false);
        Self {
            strict_transport_security,
        }
    }
}

pub async fn apply_security_headers(request: Request<Body>, next: Next) -> Response {
    let config = request
        .extensions()
        .get::<SecurityHeadersConfig>()
        .copied()
        .unwrap_or(SecurityHeadersConfig {
            strict_transport_security: false,
        });
    let mut response = next.run(request).await;
    let headers = response.headers_mut();
    headers.insert(
        header::X_CONTENT_TYPE_OPTIONS,
        HeaderValue::from_static("nosniff"),
    );
    headers.insert(
        HeaderName::from_static("x-frame-options"),
        HeaderValue::from_static("DENY"),
    );
    headers.insert(
        HeaderName::from_static("referrer-policy"),
        HeaderValue::from_static("no-referrer"),
    );
    headers.insert(
        header::CONTENT_SECURITY_POLICY,
        HeaderValue::from_static("default-src 'none'"),
    );
    if config.strict_transport_security {
        headers.insert(
            header::STRICT_TRANSPORT_SECURITY,
            HeaderValue::from_static("max-age=31536000; includeSubDomains"),
        );
    }
    response
}
