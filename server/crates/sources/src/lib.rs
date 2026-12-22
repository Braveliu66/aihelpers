use campus::{Channel, Item, Policy};
use chrono::{NaiveDate, Utc};
use reqwest::{Client, Url};
use scraper::{ElementRef, Html, Selector};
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
        let selector = Selector::parse("li a[href], .wp_article_list a[href], tr a[href]").unwrap();
        let mut result = Vec::new();
        let mut seen = HashSet::new();
        let base = Url::parse(self.endpoint()).unwrap();
        let prefix = match self.0 {
            Channel::Notices => "c1024a",
            Channel::Lectures => "c1452a",
        };
        for a in doc.select(&selector) {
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
            {
                continue;
            }
            let Some(row) = a
                .ancestors()
                .filter_map(ElementRef::wrap)
                .find(|el| matches!(el.value().name(), "li" | "tr"))
            else {
                continue;
            };
            let Some(published_on) = row
                .text()
                .filter_map(|s| NaiveDate::parse_from_str(s.trim(), "%Y-%m-%d").ok())
                .next()
            else {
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
    let mut response = client
        .get(source.endpoint())
        .send()
        .await
        .map_err(|_| "network")?;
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
