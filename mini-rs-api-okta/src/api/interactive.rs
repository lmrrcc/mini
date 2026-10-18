use super::*;
use axum::response::Html;

const FORM_STYLE: &str = "*{box-sizing:border-box}body{margin:0;padding:24px;font:16px/1.5 system-ui,sans-serif;color:#17202a;background:#fff}main{max-width:32rem;margin:auto}h1{font-size:1.5rem}label{display:block}input{display:block;width:100%;min-height:44px;margin-top:6px;padding:8px;font:inherit}button{min-height:44px;padding:10px 16px;font:inherit;margin:4px 8px 4px 0}p{overflow-wrap:anywhere}";

pub(super) struct PendingAuthorization {
    query: AuthorizeQuery,
    browser_hash: [u8; 32],
    expires_at: u64,
    attempts: u8,
}

#[derive(Deserialize)]
pub(super) struct LoginForm {
    flow: String,
    email: Option<String>,
    password: Option<String>,
    mfa_code: Option<String>,
    decision: String,
}

pub(super) async fn start(state: &AppState, query: AuthorizeQuery) -> Result<Response, ApiError> {
    let flow = random_code();
    let browser = random_code();
    let pending = PendingAuthorization {
        query,
        browser_hash: Sha256::digest(browser.as_bytes()).into(),
        expires_at: now_epoch() + 300,
        attempts: 0,
    };
    let mut response = page(
        &flow,
        &pending.query,
        state.config.mfa_test_code.is_some(),
        None,
    )?;
    response.headers_mut().insert(
        header::SET_COOKIE,
        cookie(&flow, &browser, &state.config.issuer, 300)?
            .parse()
            .map_err(|_| ApiError::ServerError)?,
    );
    let mut pending_flows = state.authorizations.write().await;
    pending_flows.retain(|_, value| value.expires_at > now_epoch());
    if pending_flows.len() >= 1024 {
        return Err(ApiError::InvalidRequest("too many pending authorizations"));
    }
    pending_flows.insert(flow, pending);
    Ok(response)
}

pub(super) async fn complete(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Form(form): Form<LoginForm>,
) -> Result<Response, ApiError> {
    if !valid_flow(&form.flow) {
        return Err(ApiError::InvalidGrant);
    }
    let browser = browser_cookie(&headers, &form.flow).ok_or(ApiError::InvalidGrant)?;
    let (query, mfa) = {
        let mut pending_flows = state.authorizations.write().await;
        let pending = pending_flows
            .get_mut(&form.flow)
            .ok_or(ApiError::InvalidGrant)?;
        if pending.expires_at <= now_epoch() || pending.attempts >= 5 {
            pending_flows.remove(&form.flow);
            return Err(ApiError::InvalidGrant);
        }
        if pending.browser_hash != <[u8; 32]>::from(Sha256::digest(browser.as_bytes())) {
            return Err(ApiError::InvalidGrant);
        }
        if form.decision == "deny" {
            let pending = pending_flows
                .remove(&form.flow)
                .ok_or(ApiError::InvalidGrant)?;
            let mut redirect = url::Url::parse(&pending.query.redirect_uri)
                .map_err(|_| ApiError::InvalidRequest("invalid redirect_uri"))?;
            redirect
                .query_pairs_mut()
                .append_pair("error", "access_denied");
            if let Some(correlation) = pending.query.state {
                redirect
                    .query_pairs_mut()
                    .append_pair("state", &correlation);
            }
            return completed_response(
                Redirect::to(redirect.as_str()),
                &form.flow,
                &state.config.issuer,
            );
        }
        if form.decision != "allow" {
            return Err(ApiError::InvalidRequest("invalid consent decision"));
        }
        pending.attempts += 1;
        let mfa_code = form.mfa_code.as_deref().filter(|value| !value.is_empty());
        let mfa = mfa_code.is_some() && mfa_code == state.config.mfa_test_code.as_deref();
        let credentials_match = form.email.as_deref() == Some(state.config.allowed_email.as_str())
            && state.config.interactive_password.is_some()
            && form.password.as_deref() == state.config.interactive_password.as_deref();
        if !credentials_match || mfa_code.is_some() && !mfa {
            return page(
                &form.flow,
                &pending.query,
                state.config.mfa_test_code.is_some(),
                Some("Credentials were not accepted."),
            );
        }
        let pending = pending_flows
            .remove(&form.flow)
            .ok_or(ApiError::InvalidGrant)?;
        (pending.query, mfa)
    };
    let (methods, context) = if mfa {
        (
            vec!["pwd".into(), "mfa".into()],
            Some(state.config.mfa_context.clone()),
        )
    } else {
        (vec!["pwd".into()], None)
    };
    let redirect = issue_authorization(
        &state,
        query,
        state.config.allowed_email.clone(),
        methods,
        context,
    )
    .await?;
    completed_response(redirect, &form.flow, &state.config.issuer)
}

fn completed_response(redirect: Redirect, flow: &str, issuer: &str) -> Result<Response, ApiError> {
    let mut response = redirect.into_response();
    response.headers_mut().insert(
        header::SET_COOKIE,
        cookie(flow, "", issuer, 0)?
            .parse()
            .map_err(|_| ApiError::ServerError)?,
    );
    Ok(response)
}

fn valid_flow(flow: &str) -> bool {
    !flow.is_empty()
        && flow.len() <= 128
        && flow
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"-_".contains(&b))
}

fn cookie(flow: &str, value: &str, issuer: &str, seconds: u16) -> Result<String, ApiError> {
    if !valid_flow(flow) {
        return Err(ApiError::ServerError);
    }
    let secure = if issuer.starts_with("https://") {
        "; Secure"
    } else {
        ""
    };
    Ok(format!("mini_oidc_{flow}={value}; Path=/oauth2/default/v1/authorize; HttpOnly; SameSite=Lax; Max-Age={seconds}{secure}"))
}

fn browser_cookie<'a>(headers: &'a HeaderMap, flow: &str) -> Option<&'a str> {
    let name = format!("mini_oidc_{flow}=");
    let mut matches = headers
        .get_all(header::COOKIE)
        .iter()
        .filter_map(|value| value.to_str().ok())
        .flat_map(|value| value.split(';'))
        .filter_map(|item| item.trim().strip_prefix(&name));
    let value = matches.next()?;
    (matches.next().is_none() && valid_flow(value)).then_some(value)
}

fn page(
    flow: &str,
    query: &AuthorizeQuery,
    mfa: bool,
    error: Option<&str>,
) -> Result<Response, ApiError> {
    let destination = url::Url::parse(&query.redirect_uri)
        .map_err(|_| ApiError::InvalidRequest("invalid redirect_uri"))?;
    let target_origin = destination.origin().ascii_serialization();
    let error = error
        .map(|value| format!("<p role=\"alert\">{}</p>", escape(value)))
        .unwrap_or_default();
    let mfa_field = if mfa {
        "<p><label>Test MFA code <input name=\"mfa_code\" type=\"text\" autocomplete=\"one-time-code\" autocapitalize=\"none\" spellcheck=\"false\" maxlength=\"256\"></label></p>"
    } else {
        ""
    };
    let document = format!(
        r#"<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Mini identity provider</title><style>{FORM_STYLE}</style></head>
<body><main><h1>Mini identity provider</h1><p>Sign in and authorize {client}.</p>{error}
<form method="post" action="/oauth2/default/v1/authorize"><input type="hidden" name="flow" value="{flow}">
<p><label>Email <input name="email" type="email" autocomplete="username" maxlength="256"></label></p>
<p><label>Password <input name="password" type="password" autocomplete="current-password" maxlength="256"></label></p>{mfa_field}
<p>Continue only if you want to share your identity with this application.</p>
<button name="decision" value="allow">Sign in and allow</button> <button name="decision" value="deny" formnovalidate>Deny</button>
</form></main></body></html>"#,
        client = escape(&query.client_id),
        flow = escape(flow)
    );
    let mut response = Html(document).into_response();
    let style_hash =
        base64::engine::general_purpose::STANDARD.encode(Sha256::digest(FORM_STYLE.as_bytes()));
    response.headers_mut().insert(header::CONTENT_SECURITY_POLICY,
        format!("default-src 'none'; style-src 'sha256-{style_hash}'; base-uri 'none'; frame-ancestors 'none'; form-action 'self' {target_origin}")
            .parse().map_err(|_| ApiError::ServerError)?);
    Ok(response)
}

fn escape(value: &str) -> String {
    value
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&#39;")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn state() -> Arc<AppState> {
        let mut state = super::super::tests::test_state();
        state.config.interactive_password = Some(uuid::Uuid::new_v4().to_string());
        state.config.mfa_test_code = Some(uuid::Uuid::new_v4().to_string());
        Arc::new(state)
    }

    async fn begin(state: &Arc<AppState>) -> (LoginForm, HeaderMap, Response) {
        let response = authorize(
            State(state.clone()),
            Query(AuthorizeQuery {
                client_id: state.config.client_id.clone(),
                redirect_uri: state.config.allowed_redirect_uris[0].clone(),
                response_type: "code".into(),
                scope: Some("openid email".into()),
                state: Some("correlation".into()),
                login_hint: Some(state.config.allowed_email.clone()),
                auto_approve: Some("1".into()),
                nonce: Some("nonce".into()),
                code_challenge: None,
                code_challenge_method: None,
            }),
        )
        .await
        .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        assert!(!response.headers().contains_key(header::LOCATION));
        let cookie = response.headers()[header::SET_COOKIE]
            .to_str()
            .unwrap()
            .split(';')
            .next()
            .unwrap();
        let flow = cookie
            .split('=')
            .next()
            .unwrap()
            .trim_start_matches("mini_oidc_")
            .to_string();
        let mut headers = HeaderMap::new();
        headers.insert(header::COOKIE, cookie.parse().unwrap());
        let form = LoginForm {
            flow,
            email: Some(state.config.allowed_email.clone()),
            password: state.config.interactive_password.clone(),
            mfa_code: None,
            decision: "allow".into(),
        };
        (form, headers, response)
    }

    async fn claims(state: &AppState, response: Response) -> IdTokenClaims {
        let location =
            url::Url::parse(response.headers()[header::LOCATION].to_str().unwrap()).unwrap();
        let query: HashMap<String, String> = location.query_pairs().into_owned().collect();
        let form = TokenForm {
            grant_type: "authorization_code".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: query.get("code").cloned(),
            redirect_uri: Some(state.config.allowed_redirect_uris[0].clone()),
            refresh_token: None,
            email: None,
            code_verifier: None,
        };
        let Json(tokens) = token_authorization_code(state, &form).await.unwrap();
        let mut validation = jsonwebtoken::Validation::new(Algorithm::RS256);
        validation.set_audience(&[&state.config.client_id]);
        jsonwebtoken::decode::<IdTokenClaims>(
            &tokens.id_token.unwrap(),
            &state.config.jwt_decoding_key,
            &validation,
        )
        .unwrap()
        .claims
    }

    #[tokio::test]
    async fn explicit_login_and_consent_preserve_password_only_claims() {
        let state = state();
        let (form, headers, page) = begin(&state).await;
        let html = String::from_utf8(
            axum::body::to_bytes(page.into_body(), 16384)
                .await
                .unwrap()
                .to_vec(),
        )
        .unwrap();
        assert!(html.contains("Sign in and allow") && html.contains("Deny"));
        let claims = claims(
            &state,
            complete(State(state.clone()), headers, Form(form))
                .await
                .unwrap(),
        )
        .await;
        assert_eq!(claims.amr, vec!["pwd"]);
        assert!(claims.acr.is_none());
        assert_eq!(claims.nonce.as_deref(), Some("nonce"));
    }

    #[tokio::test]
    async fn checked_second_factor_is_required_for_mfa_claims() {
        let state = state();
        let (mut form, headers, _) = begin(&state).await;
        let flow = form.flow.clone();
        form.mfa_code = Some("incorrect".into());
        let rejected = complete(State(state.clone()), headers.clone(), Form(form))
            .await
            .unwrap();
        assert!(!rejected.headers().contains_key(header::LOCATION));
        assert!(state.codes.read().await.is_empty());
        let form = LoginForm {
            flow,
            email: Some(state.config.allowed_email.clone()),
            password: state.config.interactive_password.clone(),
            mfa_code: state.config.mfa_test_code.clone(),
            decision: "allow".into(),
        };
        let claims = claims(
            &state,
            complete(State(state.clone()), headers, Form(form))
                .await
                .unwrap(),
        )
        .await;
        assert_eq!(claims.amr, vec!["pwd", "mfa"]);
        assert_eq!(
            claims.acr.as_deref(),
            Some(state.config.mfa_context.as_str())
        );
        assert!(claims.auth_time <= now_epoch() && claims.auth_time + 10 >= now_epoch());
    }

    #[tokio::test]
    async fn missing_browser_cookie_cannot_consume_an_authorization() {
        let state = state();
        let (form, _, _) = begin(&state).await;
        assert!(complete(State(state.clone()), HeaderMap::new(), Form(form))
            .await
            .is_err());
        assert_eq!(state.authorizations.read().await.len(), 1);
        assert!(state.codes.read().await.is_empty());
    }

    #[tokio::test]
    async fn denial_preserves_state_without_issuing_a_code_and_cannot_replay() {
        let state = state();
        let (mut form, headers, _) = begin(&state).await;
        let flow = form.flow.clone();
        form.decision = "deny".into();
        let response = complete(State(state.clone()), headers.clone(), Form(form))
            .await
            .unwrap();
        let location = response.headers()[header::LOCATION].to_str().unwrap();
        assert!(location.contains("error=access_denied") && location.contains("state=correlation"));
        assert!(state.codes.read().await.is_empty());
        let form = LoginForm {
            flow,
            email: None,
            password: None,
            mfa_code: None,
            decision: "deny".into(),
        };
        assert!(complete(State(state.clone()), headers, Form(form))
            .await
            .is_err());
    }

    #[tokio::test]
    async fn expired_or_exhausted_flow_cannot_issue_a_code() {
        let state = state();
        let (form, headers, _) = begin(&state).await;
        state
            .authorizations
            .write()
            .await
            .get_mut(&form.flow)
            .unwrap()
            .expires_at = now_epoch();
        assert!(complete(State(state.clone()), headers, Form(form))
            .await
            .is_err());
        let (form, headers, _) = begin(&state).await;
        state
            .authorizations
            .write()
            .await
            .get_mut(&form.flow)
            .unwrap()
            .attempts = 5;
        assert!(complete(State(state.clone()), headers, Form(form))
            .await
            .is_err());
        assert!(state.codes.read().await.is_empty());
    }

    #[test]
    fn rendered_client_identifiers_are_escaped() {
        assert_eq!(escape("<script>\"'&"), "&lt;script&gt;&quot;&#39;&amp;");
    }
}
