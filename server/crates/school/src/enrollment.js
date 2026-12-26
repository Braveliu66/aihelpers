(() => {
    if (location.origin !== 'https://fanruan.hitwh.edu.cn') return null;
    const profileOnly = /*profile*/false;
    const identityOnly = /*identity*/false;
    const keys = identityOnly ? ['学号'] : profileOnly ? ['学号','性别'] : ['学号','性别','学籍状态','年级','学院'];
    const visible = el => el.getClientRects().length && getComputedStyle(el).visibility !== 'hidden';
    const found = {};
    for (const cell of document.querySelectorAll('td,th')) {
        if (cell.colSpan !== 1 || !visible(cell)) continue;
        const label = cell.innerText.replace(/[\s：:]/g, '');
        if (!keys.includes(label)) continue;
        const next = cell.nextElementSibling;
        if (label in found || !next?.matches('td,th') || next.colSpan !== 2 || !visible(next)) return null;
        found[label] = next.innerText.trim();
    }
    if (identityOnly) return found['学号'] ? found : null;
    return found['学号'] && (profileOnly ? '性别' : '学籍状态') in found ? found : null;
})()
