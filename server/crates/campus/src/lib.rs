use chrono::{DateTime, NaiveDate, Utc};
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Channel {
    Notices,
    Lectures,
}

impl Channel {
    pub const ALL: [Self; 2] = [Self::Notices, Self::Lectures];
    pub fn name(self) -> &'static str {
        match self {
            Self::Notices => "notices",
            Self::Lectures => "lectures",
        }
    }
}

#[derive(Clone, Default, PartialEq, Eq, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct Policy {
    pub enabled: bool,
    pub manual_only: bool,
    pub evidence: String,
    pub allowed_until: Option<DateTime<Utc>>,
    pub interval_seconds: u32,
    pub retain_hours: u32,
    pub withdrawn: Vec<String>,
}

impl Policy {
    pub fn allowed(&self, now: DateTime<Utc>) -> bool {
        self.blocked_reason(now).is_none()
    }

    pub fn blocked_reason(&self, now: DateTime<Utc>) -> Option<&'static str> {
        match self.allowed_until {
            _ if !self.enabled => Some("采集开关已关闭"),
            _ if self.evidence.trim().is_empty() => Some("缺少接入依据"),
            None => Some("缺少授权有效期"),
            Some(end) if end <= now => Some("授权已到期"),
            _ if self.interval_seconds == 0 => Some("未设置采集间隔"),
            _ if !(1..=87600).contains(&self.retain_hours) => Some("保留期限无效"),
            _ => None,
        }
    }
}

#[derive(Clone, Debug, Serialize)]
pub struct Item {
    pub id: String,
    pub channel: String,
    pub title: String,
    pub published_on: NaiveDate,
    pub publisher: Option<String>,
    pub url: String,
    pub verified_at: DateTime<Utc>,
}

#[derive(Default, Clone, Copy, Serialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Status {
    #[default]
    Disabled,
    Pending,
    Current,
    Failed,
}

#[derive(Default, Clone, Serialize)]
pub struct Section {
    pub status: Status,
    pub last_success: Option<DateTime<Utc>>,
    pub items: Vec<Item>,
    pub total: usize,
}
