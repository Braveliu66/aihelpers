//! 走查和手机登录共用校方验证控件，信任设备仅在统一认证来源操作。
use chromiumoxide::Page;
use tokio::time::{Duration, timeout};

async fn native_trust(page: &Page) -> bool {
    let Ok(buttons) = page.find_elements("button").await else {
        return false;
    };
    let mut target = None;
    for button in buttons {
        let text = button.inner_text().await.ok().flatten().unwrap_or_default();
        if !text
            .split_whitespace()
            .collect::<String>()
            .starts_with("信任此设备")
        {
            continue;
        }
        if button.clickable_point().await.is_err() {
            continue;
        }
        if target.is_some() {
            return false;
        }
        target = Some(button);
    }
    let Some(button) = target else { return false };
    let Some(point) = crate::entry::target_point(&button).await else {
        return false;
    };
    let _ = timeout(Duration::from_secs(2), page.click(point)).await;
    true
}

async fn confirm_trust(page: &Page) -> Result<bool, &'static str> {
    if page
        .evaluate("location.origin === 'https://ids.hit.edu.cn'")
        .await
        .ok()
        .and_then(|v| v.into_value::<bool>().ok())
        != Some(true)
    {
        return Err("check_mfa_origin");
    }
    // 页面可能先画出提示，随后才绑定按钮事件。应等待按钮启用、遮罩撤去。
    for attempt in 0..2 {
        let ready = page.evaluate(r#"(() => {
            if(location.origin!=='https://ids.hit.edu.cn'||document.readyState==='loading')return false;
            const visible=[...document.querySelectorAll('button')].filter(b=>{
                if(!b.innerText.replace(/\s/g,'').startsWith('信任此设备')||b.disabled)return false;
                const r=b.getBoundingClientRect();
                return r.width>0 && r.height>0 && b.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));
            });
            return visible.length===1;
        })()"#).await.ok().and_then(|v|v.into_value::<bool>().ok())==Some(true);
        if !ready || !native_trust(page).await {
            return Ok(false);
        }
        println!("TRUST_DISPATCHED {}", attempt + 1);
        let mut ticks = crate::entry::page_checks();
        for _ in 0..24 {
            ticks.tick().await;
            if let Ok(state) = crate::entry::observe(page).await
                && state != "WAITING_DEVICE_TRUST"
            {
                println!("TRUST_PROMPT_CLOSED {state}");
                return Ok(true);
            }
        }
    }
    Err("trust_not_confirmed")
}

#[derive(Clone, Copy)]
pub enum Method {
    App,
    Sms,
}

pub struct Verification {
    method: Option<Method>,
    selected: bool,
    requested: bool,
    submitted: bool,
    trusted: bool,
}

impl Verification {
    pub fn new(method: Option<Method>) -> Self {
        Self {
            method,
            selected: false,
            requested: false,
            submitted: false,
            trusted: false,
        }
    }

    pub async fn advance(
        &mut self,
        page: &Page,
        state: &str,
    ) -> Result<Option<&'static str>, &'static str> {
        let action = match (state, self.method) {
            ("WAITING_DEVICE_TRUST", _) if !self.trusted => {
                self.trusted = confirm_trust(page).await?;
                return Ok(self.trusted.then_some("TRUST_CLICKED"));
            }
            ("WAITING_MFA", Some(Method::Sms)) if !self.selected => "sms",
            ("WAITING_MFA", Some(Method::App)) if !self.selected => "app",
            ("WAITING_MFA", Some(Method::Sms)) if !self.requested => "send_sms",
            ("WAITING_MFA", Some(Method::App)) if !self.requested => "send_app",
            ("WAITING_MFA", Some(_)) if !self.submitted => "submit",
            _ => return Ok(None),
        };
        // 只插入上述固定操作名，绝不拼入账号或验证码。失败不重放点击。
        let script = include_str!("mfa.js").replace("__ACTION__", action);
        let done = page
            .evaluate(script)
            .await
            .map_err(|_| "mfa_action_uncertain")?
            .into_value::<Option<bool>>()
            .map_err(|_| "check_mfa_controls")?
            .ok_or("check_mfa_controls")?;
        if !done {
            return Ok(None);
        }
        Ok(Some(match action {
            "sms" | "app" => {
                self.selected = true;
                "METHOD_SELECTED"
            }
            "send_sms" | "send_app" => {
                self.requested = true;
                "CODE_REQUEST_CLICKED"
            }
            _ => {
                self.submitted = true;
                "MFA_LOGIN_CLICKED"
            }
        }))
    }
}

#[cfg(test)]
mod tests {
    #[tokio::test]
    #[ignore = "requires Chromium"]
    async fn trust_dispatches_a_real_click_without_selecting_decline_unattended() {
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root)
            .launch_mobile(false)
            .await
            .unwrap();
        let page = session
            .browser()
            .new_page("data:text/html,<html><body></body></html>")
            .await
            .unwrap();
        page.evaluate(r#"document.body.innerHTML='<button>不信任此设备</button><button><span>信任此设备</span></button>';window.IntersectionObserver=class{observe(){}};document.onclick=e=>{document.title=e.isTrusted?e.target.innerText:"synthetic"};document.querySelectorAll("button")[1].click()"#).await.unwrap();
        assert_eq!(
            page.get_title().await.unwrap().as_deref(),
            Some("synthetic")
        );
        assert_eq!(super::confirm_trust(&page).await, Err("check_mfa_origin"));
        assert!(super::native_trust(&page).await);
        assert_eq!(
            page.get_title().await.unwrap().as_deref(),
            Some("信任此设备")
        );
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }
}
