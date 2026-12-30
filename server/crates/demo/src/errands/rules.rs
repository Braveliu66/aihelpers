pub fn valid_offer(
    category: &str,
    reward: i32,
    budget: i32,
    instant: bool,
    deadline: i64,
    now: i64,
) -> bool {
    matches!(category, "跑腿" | "搬运" | "代购" | "辅导" | "其他")
        && (0..=100_000).contains(&reward)
        && (0..=100_000).contains(&budget)
        && (budget == 0 || category == "代购")
        && (!instant || matches!(category, "跑腿" | "代购"))
        && now < deadline
        && deadline <= now + 30 * 86_400
}

pub struct Rights<'a> {
    pub state: &'a str,
    pub mine: bool,
    pub helper: bool,
    pub both_valid: bool,
}

impl Rights<'_> {
    pub fn can_message(&self) -> bool {
        (self.mine || self.helper)
            && self.both_valid
            && matches!(self.state, "active" | "submitted")
    }

    pub fn can_submit(&self) -> bool {
        self.helper && self.both_valid && self.state == "active"
    }

    pub fn can_complete(&self) -> bool {
        self.mine && self.both_valid && self.state == "submitted"
    }

    pub fn can_cancel(&self) -> bool {
        match self.state {
            "pending" | "open" => self.mine,
            "active" => self.mine || self.helper,
            "submitted" => (self.mine || self.helper) && !self.both_valid,
            _ => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn offers_separate_reward_from_shopping_budget_and_limit_instant_acceptance() {
        let now = 100;
        let valid = |kind, reward, budget, instant, deadline| {
            valid_offer(kind, reward, budget, instant, deadline, now)
        };
        assert!(valid("代购", 100_000, 100_000, true, now + 30 * 86_400));
        assert!(valid("跑腿", 0, 0, true, now + 1));
        assert!(valid("辅导", 0, 0, false, now + 1));
        assert!(!valid("跑腿", 1, 1, false, now + 1));
        assert!(!valid("代购", -1, 0, false, now + 1));
        assert!(!valid("代购", 0, 100_001, false, now + 1));
        assert!(!valid("搬运", 0, 0, true, now + 1));
        assert!(!valid("未知", 0, 0, false, now + 1));
        assert!(!valid("其他", 0, 0, false, now));
        assert!(!valid("其他", 0, 0, false, now + 30 * 86_400 + 1));
    }

    #[test]
    fn only_current_participants_can_chat_and_the_remaining_party_can_cancel() {
        for state in ["active", "submitted"] {
            for (mine, helper) in [(true, false), (false, true)] {
                let mut rights = Rights {
                    state,
                    mine,
                    helper,
                    both_valid: true,
                };
                assert!(rights.can_message());
                assert_eq!(rights.can_cancel(), state == "active");
                rights.both_valid = false;
                assert!(!rights.can_message());
                assert!(rights.can_cancel());
            }
            let other = Rights {
                state,
                mine: false,
                helper: false,
                both_valid: true,
            };
            assert!(!other.can_message());
            assert!(!other.can_cancel());
        }
        for state in ["pending", "open", "done", "cancelled", "removed"] {
            let owner = Rights {
                state,
                mine: true,
                helper: false,
                both_valid: true,
            };
            assert!(!owner.can_message());
            assert_eq!(owner.can_cancel(), matches!(state, "pending" | "open"));
        }
    }
}
