(() => {
    if (location.origin !== 'https://ids.hit.edu.cn') return false;
    const boxes = document.querySelectorAll('input#rememberMe[type=checkbox][name=rememberMe]');
    const box = boxes[0], form = document.querySelector('input[type=password]')?.form;
    if (boxes.length !== 1 || !form || box.form !== form || box.disabled || !box.getClientRects().length) return false;
    if (!box.checked) box.click();
    return box.checked && new FormData(form).has('rememberMe');
})()
