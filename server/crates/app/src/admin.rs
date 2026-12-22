//! Operator-only tools. No outbound requests, credentials or changes to the public snapshot.
use axum::{
    Json, Router,
    extract::{Path, Request, State},
    http::{StatusCode, header},
    middleware::{self, Next},
    response::Response,
    routing::{get, post, put},
};
use campus::{Channel, Item};
use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sources::{SourceAdapter, Today};
use std::{
    collections::BTreeMap,
    sync::{Arc, Mutex},
};
use storage::Store;

#[derive(Serialize)]
struct Preview {
    inspected_at: DateTime<Utc>,
    items: Vec<Item>,
}

#[derive(Clone)]
struct Admin {
    store: Store,
    previews: Arc<Mutex<BTreeMap<String, Preview>>>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Draft {
    label: String,
    notices: bool,
    lectures: bool,
}

async fn authorize(
    State(token): State<String>,
    req: Request,
    next: Next,
) -> Result<Response, StatusCode> {
    let headers = req.headers();
    if headers.get(header::HOST).and_then(|h| h.to_str().ok()) != Some("127.0.0.1:8080")
        || headers
            .get(header::ORIGIN)
            .is_some_and(|h| h != "http://127.0.0.1:8080")
        || headers
            .get(header::AUTHORIZATION)
            .and_then(|h| h.to_str().ok())
            != Some(token.as_str())
    {
        return Err(StatusCode::UNAUTHORIZED);
    }
    Ok(next.run(req).await)
}

async fn read(State(a): State<Admin>) -> Result<Json<Value>, StatusCode> {
    let draft = a.store.account_draft().await.map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?
        .map(|(label,notices,lectures)| json!({"label":label,"notices":notices,"lectures":lectures}));
    let previews = a.previews.lock().unwrap();
    Ok(Json(json!({"draft":draft,"previews":*previews})))
}

async fn save(State(a): State<Admin>, Json(input): Json<Draft>) -> Result<StatusCode, StatusCode> {
    let label = input.label.trim();
    if !(1..=40).contains(&label.chars().count())
        || !(input.notices || input.lectures)
        || !label
            .chars()
            .all(|c| c.is_alphanumeric() || " -_".contains(c))
        || label.chars().all(|c| c.is_numeric())
    {
        return Err(StatusCode::BAD_REQUEST);
    }
    a.store
        .save_account_draft(label, input.notices, input.lectures)
        .await
        .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
    Ok(StatusCode::NO_CONTENT)
}

async fn clear(State(a): State<Admin>) -> Result<StatusCode, StatusCode> {
    a.store
        .clear_account_draft()
        .await
        .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
    Ok(StatusCode::NO_CONTENT)
}

async fn preview(
    State(a): State<Admin>,
    Path(name): Path<String>,
    html: String,
) -> Result<Json<Value>, StatusCode> {
    let channel = Channel::ALL
        .into_iter()
        .find(|c| c.name() == name)
        .ok_or(StatusCode::NOT_FOUND)?;
    if html.len() > 2_000_000 {
        return Err(StatusCode::PAYLOAD_TOO_LARGE);
    }
    let items = Today(channel)
        .parse(&html)
        .map_err(|_| StatusCode::UNPROCESSABLE_ENTITY)?;
    let count = items.len();
    if count > 100 {
        return Err(StatusCode::PAYLOAD_TOO_LARGE);
    }
    a.previews.lock().unwrap().insert(
        name,
        Preview {
            inspected_at: Utc::now(),
            items,
        },
    );
    Ok(Json(json!({"count":count})))
}

async fn clear_previews(State(a): State<Admin>) -> StatusCode {
    a.previews.lock().unwrap().clear();
    StatusCode::NO_CONTENT
}

pub fn routes(store: Store) -> Router {
    let token = std::fs::read_to_string("../.local/admin.token").unwrap_or_default();
    let token = token.trim();
    if token.len() != 64 || !token.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Router::new();
    }
    let admin = Admin {
        store,
        previews: Default::default(),
    };
    let cleanup = admin.clone();
    tokio::spawn(async move {
        loop {
            tokio::time::sleep(std::time::Duration::from_secs(30)).await;
            cleanup
                .previews
                .lock()
                .unwrap()
                .retain(|_, p| Utc::now() - p.inspected_at < chrono::Duration::minutes(30));
        }
    });
    Router::new()
        .route("/admin", get(read))
        .route("/admin/account", put(save).delete(clear))
        .route("/admin/preview/{channel}", post(preview))
        .route("/admin/preview", axum::routing::delete(clear_previews))
        .route_layer(middleware::from_fn_with_state(
            format!("Bearer {token}"),
            authorize,
        ))
        .with_state(admin)
}
