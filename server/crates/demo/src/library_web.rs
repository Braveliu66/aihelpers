use crate::auth::Accounts;
use axum::{
    Router,
    response::{IntoResponse, Redirect},
    routing::get,
};

fn asset(mime: &'static str, content: &'static str) -> impl IntoResponse {
    (
        [
            ("content-type", mime),
            ("x-content-type-options", "nosniff"),
            ("referrer-policy", "no-referrer"),
            (
                "content-security-policy",
                "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; object-src 'none'",
            ),
        ],
        content,
    )
}

pub fn routes() -> Router<Accounts> {
    Router::new()
        .route("/library", get(async || Redirect::permanent("/library/")))
        .route(
            "/library/sw.js",
            get(async || {
                asset(
                    "text/javascript; charset=utf-8",
                    include_str!("../library/sw.js"),
                )
            }),
        )
        .route(
            "/library/",
            get(async || {
                asset(
                    "text/html; charset=utf-8",
                    include_str!("../library/index.html"),
                )
            }),
        )
        .route(
            "/library/library.css",
            get(async || {
                asset(
                    "text/css; charset=utf-8",
                    include_str!("../library/library.css"),
                )
            }),
        )
        .route(
            "/library/library.js",
            get(async || {
                asset(
                    "text/javascript; charset=utf-8",
                    include_str!("../library/library.js"),
                )
            }),
        )
}
