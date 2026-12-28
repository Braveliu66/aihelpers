//! 专用浏览器内的公开请求。只运行本地读取脚本，拒绝额外导航与跨站重定向。
use super::{JOB_ORIGIN, Result, TODAY, Url, collect::same_page, json};
use base64::{Engine, engine::general_purpose::STANDARD};
use chromiumoxide::{
    Browser, Page,
    cdp::browser_protocol::{
        fetch::{
            ContinueRequestParams, EnableParams, EventRequestPaused, FailRequestParams,
            FulfillRequestParams,
        },
        network::{ErrorReason, SetBypassServiceWorkerParams},
    },
};
use futures_util::StreamExt;
use reqwest::RequestBuilder;
use std::time::Duration;

const NETWORK: &str = "network";
const SCRIPT: &str = include_str!("public_fetch.js");

pub(super) async fn open(browser: &Browser, origin: &str) -> Result<Page> {
    let page = browser.new_page("about:blank").await.map_err(|_| NETWORK)?;
    page.execute(SetBypassServiceWorkerParams::new(true))
        .await
        .map_err(|_| NETWORK)?;
    let mut events = page
        .event_listener::<EventRequestPaused>()
        .await
        .map_err(|_| NETWORK)?;
    page.execute(EnableParams::default())
        .await
        .map_err(|_| NETWORK)?;
    // 用本地空文档承载同源 fetch，避免加载学校页面脚本、图片和跟踪资源。
    let url = format!("{origin}/");
    let document = async {
        let event = events.next().await.ok_or(NETWORK)?;
        if event.request.url != url {
            return Err(NETWORK);
        }
        let body =
            STANDARD.encode("<!doctype html><meta charset=utf-8><link rel=icon href=data:,>");
        let reply = FulfillRequestParams::builder()
            .request_id(event.request_id.clone())
            .response_code(200)
            .body(body)
            .build()
            .map_err(|_| NETWORK)?;
        page.execute(reply).await.map_err(|_| NETWORK)?;
        Ok(())
    };
    tokio::try_join!(document, async {
        page.goto(url.as_str()).await.map_err(|_| NETWORK)
    })?;
    Ok(page)
}

pub(super) fn origin(today: bool) -> &'static str {
    if today { TODAY } else { JOB_ORIGIN }
}

pub(super) async fn read(page: &Page, request: RequestBuilder, expected: &str) -> Result<String> {
    let req = request.build().map_err(|_| NETWORK)?;
    let url = req.url();
    if url.origin().ascii_serialization() != expected
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return Err("authorization_changed");
    }
    let body = req
        .body()
        .map(|b| {
            b.as_bytes()
                .and_then(|v| std::str::from_utf8(v).ok())
                .ok_or(NETWORK)
        })
        .transpose()?;
    let input = json!({"url":url.as_str(),"form":body});
    let script = format!("({SCRIPT})({input})");
    let mut events = page
        .event_listener::<EventRequestPaused>()
        .await
        .map_err(|_| NETWORK)?;
    let guard = async {
        let mut count = 0;
        while let Some(e) = events.next().await {
            let allowed = match count {
                0 => e.request.url == url.as_str() && e.request.method == req.method().as_str(),
                1 => Url::parse(&e.request.url).is_ok_and(|next| same_page(url, &next)),
                _ => false,
            };
            if !allowed {
                let _ = page
                    .execute(FailRequestParams::new(
                        e.request_id.clone(),
                        ErrorReason::BlockedByClient,
                    ))
                    .await;
                return Err("restricted");
            }
            count += 1;
            page.execute(ContinueRequestParams::new(e.request_id.clone()))
                .await
                .map_err(|_| NETWORK)?;
        }
        Err(NETWORK)
    };
    tokio::select! {
        r=guard=>r,
        _=tokio::time::sleep(Duration::from_secs(25))=>Err(NETWORK),
        result=page.evaluate_expression(script)=>{
            let (status,body):(i32,String)=result.map_err(|_|NETWORK)?.into_value().map_err(|_|NETWORK)?;
            match status {
                200=>Ok(body),
                401|403=>Err("restricted"),
                -1=>Err("oversize"),
                -2=>Err("encoding"),
                _=>Err("http_status")
            }
        }
    }
}
