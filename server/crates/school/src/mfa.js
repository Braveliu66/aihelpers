(() => {
    if (location.origin !== 'https://ids.hit.edu.cn') return null;
    const action = '__ACTION__';
    const visible = css => [...document.querySelectorAll(css)].filter(e =>
        e.getClientRects().length && getComputedStyle(e).visibility === 'visible');
    const one = items => items.length === 1 ? items[0] : null;
    const byText = (css, label) => one(visible(css).filter(e => e.innerText.replace(/\s/g, '') === label));
    const click = e => {
        if (!e || e.disabled) return null;
        e.click();
        return true;
    };
    if (action === 'sms') return click(byText('[id=tab_3]', '短信验证码'));
    if (action === 'app') return click(byText('span', '哈工大APP验证码'));
    const code = one(visible('input[placeholder="请输入"]:enabled'));
    if (!code) return null;
    if (action === 'submit') {
        if (!/^\d{6}$/.test(code.value)) return false;
        return click(byText('button', '登录'));
    }
    // 切换方式后等待校方回显用户名。短信方式还应出现掩码手机号。
    const user = one(visible('input:disabled'));
    if (!user?.value.trim() || (action === 'send_sms') !== /\d.*\*+.*\d/.test(user.value)) return false;
    return click(byText('button', '获取验证码'));
})()
