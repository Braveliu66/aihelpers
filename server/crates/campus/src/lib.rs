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
    pub evidence: String,
    pub allowed_until: Option<DateTime<Utc>>,
    pub interval_seconds: u32,
    pub retain_hours: u32,
    pub withdrawn: Vec<String>,
}

impl Policy {
    pub fn allowed(&self, now: DateTime<Utc>) -> bool {
        self.enabled
            && !self.evidence.trim().is_empty()
            && self.allowed_until.is_some_and(|d| d > now)
            && self.interval_seconds > 0
            && (1..=87600).contains(&self.retain_hours)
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
