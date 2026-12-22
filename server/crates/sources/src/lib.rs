use campus::{Channel, Item, Policy};
use chrono::{NaiveDate, Utc};
use reqwest::{Client, Url};
use scraper::{Html, Selector};
use std::{collections::HashSet, time::Duration};

const ORIGIN: &str = "https://today.hitwh.edu.cn";
pub trait SourceAdapter {
    fn endpoint(&self) -> &'static str;
    fn parse(&self, html: &str) -> Result<Vec<Item>, &'static str>;
}

pub struct Today(pub Channel);

pub fn plan(channel: Channel, policy: &Policy) -> Option<Today> {
    policy.allowed(Utc::now()).then_some(Today(channel))
}

impl SourceAdapter for Today {
    fn endpoint(&self) -> &'static str {
        match self.0 {
            Channel::Notices => "https://today.hitwh.edu.cn/1024/list.htm",
            Channel::Lectures => "https://today.hitwh.edu.cn/xsjz/list.htm",
        }
    }
    fn parse(&self, html: &str) -> Result<Vec<Item>, &'static str> {
        let doc = Html::parse_document(html);
        let rows = Selector::parse(".list_list_wrap ul > li").unwrap();
        let dates = Selector::parse("span.news-time2").unwrap();
        let links = Selector::parse("a[href]").unwrap();
        let mut result = Vec::new();
        let mut seen = HashSet::new();
        let base = Url::parse(self.endpoint()).unwrap();
        let prefix = match self.0 {
            Channel::Notices => "c1024a",
            Channel::Lectures => "c1452a",
        };
        for row in doc.select(&rows) {
            let Some(a) = row.select(&links).next() else {
                continue;
            };
            let Ok(link) = base.join(a.attr("href").unwrap_or_default()) else {
                continue;
            };
            if link.origin() != base.origin()
                || link.query().is_some()
                || link.fragment().is_some()
                || !link.username().is_empty()
                || link.password().is_some()
            {
                continue;
            }
            let segments: Vec<_> = link.path().split('/').collect();
            let ["", year, day, slug, "page.htm"] = segments.as_slice() else {
                continue;
            };
            let Some(number) = slug.strip_prefix(prefix) else {
                continue;
            };
            if number.is_empty()
                || number.len() > 20
                || !number.bytes().all(|c| c.is_ascii_digit())
                || year.len() != 4
                || day.len() != 4
                || !year.bytes().chain(day.bytes()).all(|b| b.is_ascii_digit())
            {
                continue;
            }
            let Some(published_on) = row.select(&dates).next().and_then(|s| {
                NaiveDate::parse_from_str(s.text().collect::<String>().trim(), "%Y-%m-%d").ok()
            }) else {
                continue;
            };
            let title = a
                .attr("title")
                .filter(|t| !t.trim().is_empty())
                .map(str::to_owned)
                .unwrap_or_else(|| a.text().collect::<String>())
                .trim()
                .to_owned();
            if title.is_empty() || title.chars().count() > 300 || !seen.insert(number.to_string()) {
                continue;
            }
            result.push(Item {
                id: format!("{}-{number}", self.0.name()),
                channel: self.0.name().into(),
                title,
                published_on,
                publisher: None,
                url: format!("{ORIGIN}{}", link.path()),
                verified_at: Utc::now(),
            });
        }
        if result.is_empty() {
            Err("unrecognized_list")
        } else {
            Ok(result)
        }
    }
}

pub fn client() -> Result<Client, reqwest::Error> {
    Client::builder()
        .timeout(Duration::from_secs(10))
        .redirect(reqwest::redirect::Policy::none())
        .user_agent("AIHelper/0.1 (campus public list)")
        .build()
}

// Only the fixed public list is requested. Never follow article or attachment links.
pub async fn collect(
    client: &Client,
    channel: Channel,
    policy: &Policy,
) -> Result<Vec<Item>, &'static str> {
    let source = plan(channel, policy).ok_or("disabled")?;
    fetch_list(client, &source, policy, source.endpoint()).await
}

async fn fetch_list(
    client: &Client,
    source: &impl SourceAdapter,
    policy: &Policy,
    endpoint: &str,
) -> Result<Vec<Item>, &'static str> {
    if !policy.allowed(Utc::now()) {
        return Err("disabled");
    }
    let mut response = client
        .get(endpoint)
        .send()
        .await
        .map_err(|e| if e.is_timeout() { "timeout" } else { "network" })?;
    match response.status().as_u16() {
        401 | 403 => return Err("restricted"),
        429 => return Err("rate_limited"),
        _ => {}
    }
    if !response.status().is_success() {
        return Err("http");
    }
    let mut html = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| "read")? {
        if html.len() + chunk.len() > 2_000_000 {
            return Err("oversize");
        }
        html.extend_from_slice(&chunk);
    }
    source.parse(std::str::from_utf8(&html).map_err(|_| "encoding")?)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::TcpListener;

    #[tokio::test]
    async fn http_gate_list_and_redirect() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let endpoint = format!("http://{}/list.htm", listener.local_addr().unwrap());
        let source = Today(Channel::Notices);
        let client = client().unwrap();
        let mut policy = Policy::default();
        let result = fetch_list(&client, &source, &policy, &endpoint).await;
        assert_eq!(result.unwrap_err(), "disabled");
        listener.set_nonblocking(true).unwrap();
        assert_eq!(
            listener.accept().unwrap_err().kind(),
            std::io::ErrorKind::WouldBlock
        );
        listener.set_nonblocking(false).unwrap();
        let server = std::thread::spawn(move || {
            for reply in [
                "200 OK\r\nConnection: close\r\n\r\n<div class=list_list_wrap><ul><li><span class=news-time2>2026-01-15</span><a href=\"/2026/0115/c1024a77/page.htm\">通知示例</a></li></ul></div>",
                "302 Found\r\nLocation: /restricted\r\nConnection: close\r\n\r\n",
            ] {
                let (mut socket, _) = listener.accept().unwrap();
                let mut buffer = [0; 1024];
                let n = socket.read(&mut buffer).unwrap();
                assert!(buffer[..n].starts_with(b"GET /list.htm "));
                write!(socket, "HTTP/1.1 {reply}").unwrap();
            }
        });
        policy.enabled = true;
        policy.interval_seconds = 60;
        policy.retain_hours = 1;
        policy.allowed_until = Some(Utc::now() + chrono::Duration::hours(1));
        assert!(!policy.allowed(Utc::now()));
        policy.evidence = "loopback-test".into();
        let result = fetch_list(&client, &source, &policy, &endpoint)
            .await
            .unwrap();
        assert_eq!(result[0].id, "notices-77");
        assert_eq!(
            fetch_list(&client, &source, &policy, &endpoint)
                .await
                .unwrap_err(),
            "http"
        );
        server.join().unwrap();
        policy.allowed_until = Some(Utc::now());
        assert_eq!(
            fetch_list(&client, &source, &policy, &endpoint)
                .await
                .unwrap_err(),
            "disabled"
        );
    }
}
