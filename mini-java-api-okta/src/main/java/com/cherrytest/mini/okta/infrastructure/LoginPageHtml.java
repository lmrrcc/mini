package com.cherrytest.mini.okta.infrastructure;

import com.cherrytest.mini.okta.application.Interaction;
import com.cherrytest.mini.okta.domain.Digests;
import com.cherrytest.mini.okta.domain.RedirectUri;

public final class LoginPageHtml {
    static final String FORM_STYLE = "*{box-sizing:border-box}body{margin:0;padding:24px;font:16px/1.5 system-ui,"
            + "sans-serif;color:#17202a;background:#fff}main{max-width:32rem;margin:auto}h1{font-size:1.5rem}"
            + "label{display:block}input{display:block;width:100%;min-height:44px;margin-top:6px;padding:8px;"
            + "font:inherit}button{min-height:44px;padding:10px 16px;font:inherit;margin:4px 8px 4px 0}"
            + "p{overflow-wrap:anywhere}";
    private static final String STYLE_HASH = Digests.sha256Base64(FORM_STYLE);
    private static final String SECOND_FACTOR_FIELD = "<p><label>Test MFA code <input name=\"mfa_code\" type=\"text\" "
            + "autocomplete=\"one-time-code\" autocapitalize=\"none\" spellcheck=\"false\" maxlength=\"256\"></label></p>";

    private LoginPageHtml() {}

    public record Rendered(String html, String contentSecurityPolicy) {}

    public static Rendered render(Interaction.LoginPage page) {
        String targetOrigin = RedirectUri.parse(page.redirectUri()).origin();
        String error = page.error();
        String html = """
                <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Mini identity provider</title><style>%s</style></head>
                <body><main><h1>Mini identity provider</h1><p>Sign in and authorize %s.</p>%s
                <form method="post" action="/oauth2/default/v1/authorize"><input type="hidden" name="flow" value="%s">
                <p><label>Email <input name="email" type="email" autocomplete="username" maxlength="256"></label></p>
                <p><label>Password <input name="password" type="password" autocomplete="current-password" maxlength="256"></label></p>%s
                <p>Continue only if you want to share your identity with this application.</p>
                <button name="decision" value="allow">Sign in and allow</button> <button name="decision" value="deny" formnovalidate>Deny</button>
                </form></main></body></html>"""
                .formatted(
                        FORM_STYLE,
                        escape(page.clientId()),
                        error == null ? "" : "<p role=\"alert\">" + escape(error) + "</p>",
                        escape(page.flow()),
                        page.secondFactor() ? SECOND_FACTOR_FIELD : "");
        String policy = "default-src 'none'; style-src 'sha256-" + STYLE_HASH
                + "'; base-uri 'none'; frame-ancestors 'none'; form-action 'self' " + targetOrigin;
        return new Rendered(html, policy);
    }

    public static String escape(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
