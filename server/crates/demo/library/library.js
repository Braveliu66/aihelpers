const $ = selector => document.querySelector(selector);
const labels = { all: "全部资料", star: "收藏", note: "笔记", link: "链接", file: "文件", trash: "回收站" };
const kinds = Object.keys(labels);
const limit = 32 * 1024 * 1024;
const sessionKey = "library.session";
const api = "/api/v1/library/";
let space, catalog = [], filter = "all", tag = "", selected, rendering = 0, pageSize = 60;
let previewURL, noticeTimer, searchTimer, expiryTimer, editor;
const drafts = new Map();
const order = new Intl.Collator("zh-CN", { numeric: true });

function make(name, className = "", content = "") {
    const node = document.createElement(name);
    if (className) node.className = className;
    node.textContent = content;
    return node;
}
function icon(id) {
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    const use = document.createElementNS(svg.namespaceURI, "use");
    use.setAttribute("href", "#i-" + id);
    svg.setAttribute("aria-hidden", "true");
    svg.append(use);
    return svg;
}
function button(label, action, symbol, compact = false) {
    const node = make("button");
    node.type = "button";
    node.title = label;
    node.setAttribute("aria-label", label);
    if (symbol) node.append(icon(symbol));
    if (!compact) node.append(label);
    node.onclick = () => run(action);
    return node;
}
function size(bytes) {
    return bytes >= 1048576 ? (bytes / 1048576).toFixed(1) + " MiB" :
        bytes >= 1024 ? (bytes / 1024).toFixed(1) + " KiB" : bytes + " B";
}
function notify(text) {
    const node = $("#notice");
    clearTimeout(noticeTimer);
    ($("dialog[open]") || document.body).append(node);
    node.textContent = text;
    node.hidden = false;
    noticeTimer = setTimeout(() => node.hidden = true, 4500);
}
class Feedback extends Error {}
async function run(action) {
    try {
        await action();
    } catch (error) {
        if (error.name === "AbortError") return;
        notify(error instanceof Feedback ? error.message :
            error.name === "QuotaExceededError" ? "浏览器空间不足，请先导出文件并释放空间。" :
            "操作未完成，请检查本机存储权限与网络。");
    }
}

// Each account uses its own database. Keep extracted text and binary data out of list reads.
function openDB(owner) {
    return new Promise((resolve, reject) => {
        const request = indexedDB.open("wxd.library." + (owner ? "account." + owner : "local"), 1);
        request.onupgradeneeded = () => {
            const db = request.result;
            db.createObjectStore("rows", { keyPath: "id" }).createIndex("duplicate", "duplicate");
            db.createObjectStore("terms").createIndex("term", "tokens", { multiEntry: true });
            for (const name of ["texts", "files", "state"]) db.createObjectStore(name);
        };
        request.onblocked = () => reject(new Feedback("请关闭其他知识库标签页再试。"));
        request.onsuccess = () => {
            request.result.onversionchange = () => request.result.close();
            resolve(request.result);
        };
        request.onerror = () => reject(request.error);
    });
}
const get = request => new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
});
const stores = ["rows", "terms", "texts", "files", "state"];
async function transaction(db, names, mode, action) {
    const tx = db.transaction(names, mode);
    const done = new Promise((resolve, reject) => {
        tx.oncomplete = resolve;
        tx.onabort = () => reject(tx.error || new Feedback("本机保存失败，资料未更改。"));
    });
    try {
        const value = await action(Object.fromEntries(names.map(name => [name, tx.objectStore(name)])));
        await done;
        return value;
    } catch (error) {
        try { tx.abort(); } catch { /* Already completed or aborted. */ }
        await done.catch(() => {});
        throw error;
    }
}
const write = (ctx, action) => transaction(ctx.db, stores, "readwrite", action);
const read = (ctx, store, id) => transaction(ctx.db, [store], "readonly", tx =>
    get(id === undefined ? tx[store].getAll() : tx[store].get(id)));

function parts(tags) {
    return [...new Set(tags.split(/[\s,，、]+/).filter(Boolean).map(t => t.replace(/^#/, "")).filter(Boolean))];
}
function link(value) {
    let url;
    try { url = new URL(value); } catch { /* Invalid address. */ }
    if (!url || !/^https?:\/\//i.test(value) || url.username || url.password ||
        /[\s\\\u007f]/.test(value) || [...value].length > 2048) return null;
    return url;
}
function clean(source) {
    return source.normalize("NFKC").toLowerCase();
}
function searchable(row, { note, body }) {
    return clean([row.title, row.tags, row.url, row.fileName, note, body].join("\n"));
}
// Bounded numeric 1- and 2-gram keys support Chinese substrings. Confirm hits against candidate text only.
function pairKey(s, i) {
    return 65536 + ((s.charCodeAt(i) * 257 + s.charCodeAt(i + 1)) & 65535);
}
function tokens(s) {
    const keys = new Set();
    for (let i = 0; i < s.length; i++) {
        keys.add(s.charCodeAt(i));
        if (i > 0) keys.add(pairKey(s, i - 1));
    }
    return [...keys];
}
async function search(ctx, query, candidates) {
    const words = clean(query).trim().split(/\s+/);
    const keys = new Set();
    for (const s of words) {
        if (s.length === 1) keys.add(s.charCodeAt(0));
        else {
            keys.add(pairKey(s, 0));
            keys.add(pairKey(s, s.length - 2));
        }
    }
    const rows = new Map(candidates.map(r => [r.id, r]));
    return transaction(ctx.db, ["terms", "texts"], "readonly", async tx => {
        const list = await Promise.all([...keys].slice(0, 12).map(k => get(tx.terms.index("term").getAllKeys(k))));
        list.sort((a, b) => a.length - b.length);
        let ids = list.shift();
        for (const matches of list) {
            const set = new Set(matches);
            ids = ids.filter(id => set.has(id));
        }
        const found = new Map();
        for (let i = 0; i < ids.length; i += 64) {
            await Promise.all(ids.slice(i, i + 64).map(async id => {
                const row = rows.get(id);
                if (!row) return;
                const metadata = searchable(row, { note: "", body: "" });
                if (words.every(w => metadata.includes(w))) {
                    found.set(id, "");
                    return;
                }
                const text = await get(tx.texts.get(id));
                const s = searchable(row, text);
                if (!words.every(w => s.includes(w))) return;
                const body = clean(text.note + "\n" + text.body);
                const position = body.indexOf(words[0]);
                found.set(id, position < 0 ? "" : body.slice(Math.max(0, position - 12), position + 50));
            }));
        }
        return found;
    });
}
function dedupKey(row) {
    if (row.kind === "file") return row.sha256;
    if (row.kind === "link") return link(row.url)?.href || row.url;
    return undefined;
}
function put(tx, row, text) {
    row.duplicate = dedupKey(row);
    row.version = crypto.randomUUID();
    tx.rows.put(row);
    tx.texts.put(text, row.id);
    tx.terms.put({ tokens: tokens(searchable(row, text)) }, row.id);
}
function fresh(kind) {
    return { id: crypto.randomUUID(), kind, revision: 0, favorite: false, hasFile: false, deleted: false,
        size: 0, fileName: "", url: "", tags: "", sha256: "" };
}
async function modify(ctx, row, changes, note, file) {
    return write(ctx, async tx => {
        const current = await get(tx.rows.get(row.id));
        if (current?.version !== row.version) throw new Feedback("资料已有更新，请重新打开后编辑。");
        const next = { ...(current || row), ...changes, changed: Date.now(), dirty: true };
        const key = dedupKey(next);
        if (key && (!current || key !== current.duplicate)) {
            const same = await get(tx.rows.index("duplicate").get(key));
            if (same) return same;
        }
        if (!current || note !== undefined || file) {
            const text = await get(tx.texts.get(row.id)) || { note: "", body: "" };
            if (note !== undefined) text.note = note;
            if (file) {
                tx.files.put(file.blob, next.sha256);
                text.body = file.body;
                next.cached = true;
            }
            put(tx, next, text);
        } else {
            next.version = crypto.randomUUID();
            tx.rows.put(next);
        }
        return next;
    });
}
async function digest(blob) {
    const hash = await crypto.subtle.digest("SHA-256", await blob.arrayBuffer());
    return Array.from(new Uint8Array(hash), n => n.toString(16).padStart(2, "0")).join("");
}
async function extract(name, blob) {
    const text = /\.(txt|md|markdown|csv|tsv|log|json|py|java|kt|rs|js|ts|c|cpp|h|sql)$/i.test(name);
    return text ? (await blob.slice(0, 1024 * 1024).text()).slice(0, 256000) : "";
}
async function importFiles(files) {
    const ctx = space;
    let added = 0, duplicate = 0, invalid = 0, last;
    for (const blob of files) {
        if (ctx !== space) return;
        const name = blob.name.trim();
        if (!name || name.length > 255 || /[\\/]/.test(name) || !blob.size || blob.size > limit) { invalid++; continue; }
        const row = fresh("file");
        const info = { fileName: name, title: name.slice(0, 200), size: blob.size, sha256: await digest(blob) };
        last = await modify(ctx, row, info, "", { blob, body: await extract(name, blob) });
        if (last.id === row.id) added++;
        else if (!last.cached) {
            await cache(ctx, last, blob);
            added++;
        } else duplicate++;
    }
    if (ctx !== space) return;
    if (last) await reveal(ctx, last);
    notify([added && "已导入 " + added + " 个文件", duplicate && "跳过 " + duplicate + " 个重复文件",
        invalid && invalid + " 个文件无效（需非空、单个不超过 32 MiB）"].filter(Boolean).join(" · "));
}
async function cache(ctx, row, blob) {
    if (blob.size !== row.size || await digest(blob) !== row.sha256) throw new Feedback("文件校验失败，请重新下载。");
    const body = await extract(row.fileName, blob);
    await write(ctx, async tx => {
        const latest = await get(tx.rows.get(row.id));
        if (!latest || latest.sha256 !== row.sha256) throw new Feedback("文件版本已更新。");
        const text = await get(tx.texts.get(row.id));
        tx.files.put(blob, row.sha256);
        put(tx, { ...latest, cached: true }, { ...text, body });
    });
}

// Sync transfers only approved fields. The local index, extracted text and cached bytes stay separate.
function payload(row, note) {
    const { title, kind, url, tags, favorite, fileName, size, sha256, deleted } = row;
    return { base: row.revision, title, kind, url, note, tags, favorite, fileName, size, sha256, deleted };
}
function expired(ctx) {
    return ctx.session && !(ctx.session.until > Date.now());
}
async function lockDesktop(ctx) {
    if (ctx !== space || !ctx.session) return;
    // Keep an unsaved editor only in this tab and only restore it for this owner.
    if (editor?.ctx === ctx && $("#editor").open) {
        drafts.set(ctx.session.owner, {
            row: editor.row, title: $("#title").value, url: $("#url").value,
            tags: $("#tags").value, note: $("#note").value
        });
    }
    await switchSpace(null);
    notify("连接已失效。请在当前标签页重新配对同一账号，继续编辑。");
}
function assertActive(ctx) {
    if (expired(ctx)) run(() => lockDesktop(ctx));
    if (ctx !== space || ctx.controller.signal.aborted) throw new DOMException("", "AbortError");
}
async function send(ctx, path, body, file = false) {
    assertActive(ctx);
    const headers = {};
    const method = body === undefined ? "GET" : path.startsWith("items/") ? "PUT" : "POST";
    if (ctx.session) headers.Authorization = "Bearer " + ctx.session.token;
    if (body !== undefined) headers["Content-Type"] = file ? "application/octet-stream" : "application/json";
    const response = await fetch(api + path, {
        method, headers, body: body === undefined || file ? body : JSON.stringify(body),
        redirect: "error", cache: "no-store", signal: ctx.controller.signal
    });
    assertActive(ctx);
    if (response.status === 401 && ctx.session) {
        await lockDesktop(ctx);
        throw new DOMException("", "AbortError");
    }
    if (!response.ok) {
        const messages = {
            400: "资料校验未通过，请检查内容。", 401: "配对码无效或已过期，请重新生成。",
            404: "未找到资料或知识库服务。", 409: "检测到其他设备修改，正在重新核对。",
            413: "资料过大。", 429: "尝试过于频繁，请稍后配对。", 507: "原件空间已满，文件保留在本机。"
        };
        const error = new Feedback(messages[response.status] || "服务器暂时无法完成操作，请稍后重试。");
        error.status = response.status;
        throw error;
    }
    if (response.status === 204) return;
    return method === "GET" && file ? response.blob() : response.json();
}
function matchesRemote(remote, row, note) {
    const fields = payload(row, note);
    delete fields.base;
    return Object.keys(fields).every(key => fields[key] === remote[key]);
}
async function receive(tx, remote, sent, sentNote) {
    const { note, ...row } = remote;
    const local = await get(tx.rows.get(row.id));
    if (local && row.revision <= Math.max(local.revision, local.conflict?.revision || 0)) return;
    const acknowledged = sent && matchesRemote(remote, sent, sentNote);
    if (acknowledged && local?.version === sent.version) {
        // Acknowledgement only: keep any open editor valid and avoid rebuilding the index.
        tx.rows.put({ ...local, revision: row.revision, hasFile: row.hasFile, dirty: false });
        return;
    }
    const text = await get(tx.texts.get(row.id)) || { body: "" };
    if (local?.dirty && !matchesRemote(remote, local, text.note)) {
        // A second local edit during upload is still pending against our newly acknowledged revision.
        if (acknowledged) {
            local.revision = row.revision;
            local.hasFile = row.hasFile;
        } else {
            local.conflict = remote;
            local.version = crypto.randomUUID();
        }
        tx.rows.put(local);
        return;
    }
    row.cached = local?.cached;
    row.changed = Date.now();
    put(tx, row, { ...text, note });
}
async function pull(ctx) {
    let after = (await read(ctx, "state", "cursor"))?.next || 0;
    for (;;) {
        const page = await send(ctx, "changes?after=" + after);
        assertActive(ctx);
        await write(ctx, async tx => {
            for (const row of page.items) await receive(tx, row);
            const current = await get(tx.state.get("cursor"));
            if (!current || current.next <= page.next) {
                const { next, usedBytes, limitBytes } = page;
                tx.state.put({ next, usedBytes, limitBytes }, "cursor");
            }
        });
        if (!page.more) return;
        after = page.next;
    }
}
function needsFile(ctx, row) {
    return ctx.session?.originals && row.cached && !row.hasFile && !row.deleted;
}
async function push(ctx, id) {
    const [row, note] = await transaction(ctx.db, ["rows", "texts"], "readonly", async tx => {
        const record = await get(tx.rows.get(id));
        return [record, (await get(tx.texts.get(id))).note];
    });
    if (row.conflict) return;
    const path = "items/" + id;
    if (row.dirty) {
        const result = await send(ctx, path, payload(row, note));
        assertActive(ctx);
        await write(ctx, tx => receive(tx, result, row, note));
    }
    if (!needsFile(ctx, row)) return;
    const current = await read(ctx, "rows", id);
    if (!current.dirty && needsFile(ctx, current)) {
        const known = ctx.uploaded.has(current.sha256);
        if (!known && current.size > ctx.remaining) {
            ctx.error = "原件空间不足，文件保留在本机。";
            return;
        }
        const blob = await read(ctx, "files", current.sha256);
        if (!blob) throw new Feedback("本机找不到原件，请重新导入。");
        if (!ctx.session.originals) return;
        const result = await send(ctx, path + "/file?base=" + current.revision, blob, true);
        assertActive(ctx);
        if (!known) ctx.remaining -= current.size;
        ctx.uploaded.add(current.sha256);
        await write(ctx, tx => receive(tx, result, current, note));
    }
}
async function copyLocal(ctx) {
    const local = { db: await openDB(null) };
    let copied = 0, skipped = 0;
    try {
        for (const row of await read(local, "rows")) {
            if (row.deleted) continue;
            const text = await read(local, "texts", row.id);
            const blob = row.cached && await read(local, "files", row.sha256);
            assertActive(ctx);
            await write(ctx, async tx => {
                const key = dedupKey(row);
                if (await get(tx.rows.get(row.id)) || (key && await get(tx.rows.index("duplicate").get(key)))) {
                    skipped++;
                    return;
                }
                if (blob) tx.files.put(blob, row.sha256);
                put(tx, { ...row, dirty: true }, text);
                copied++;
            });
        }
    } finally {
        local.db.close();
    }
    notify("已复制 " + copied + " 条，跳过 " + skipped + " 条已存在的资料。");
}
async function sync(ctx = space, copy = false) {
    if (!ctx.session || ctx.session.paused || ctx !== space) return;
    if (ctx.syncing) {
        ctx.again = true;
        return;
    }
    const controller = ctx.controller;
    ctx.syncing = true;
    ctx.error = "";
    status(ctx);
    async function perform() {
        if (controller.signal.aborted) return;
        await pull(ctx);
        const usage = await read(ctx, "state", "cursor");
        ctx.remaining = usage.limitBytes - usage.usedBytes;
        if (copy) await copyLocal(ctx);
        const rows = await read(ctx, "rows");
        ctx.uploaded = new Set(rows.filter(row => row.hasFile).map(row => row.sha256));
        const targets = rows.filter(row => !row.conflict && (row.dirty || needsFile(ctx, row)));
        for (const item of targets) {
            if (controller.signal.aborted) return;
            try {
                await push(ctx, item.id);
            } catch (error) {
                if (![400, 409, 413, 422, 507].includes(error.status)) throw error;
                if (error.status !== 409) ctx.error = error.message;
            }
        }
        if (targets.length && !controller.signal.aborted) await pull(ctx);
    }
    try {
        if (navigator.locks) await navigator.locks.request(ctx.db.name, perform);
        else await perform();
    } catch (error) {
        if (error.name !== "AbortError" && !controller.signal.aborted) {
            if (ctx !== space) throw error;
            ctx.error = error instanceof Feedback ? error.message : "暂时无法同步，待传修改保留在此浏览器。";
            notify(ctx.error + (copy ? " 请稍后在同步设置中重试复制。" : ""));
        }
    } finally {
        ctx.syncing = false;
        if (ctx === space) {
            await refresh(ctx);
            if (ctx.again) {
                ctx.again = false;
                await sync(ctx);
            }
        }
    }
}
function schedule(ctx) {
    if (!ctx.session || ctx.session.paused) return;
    clearTimeout(ctx.timer);
    ctx.timer = setTimeout(() => run(() => sync(ctx)), 400);
}
async function resolve(ctx, row, keepLocal) {
    await write(ctx, async tx => {
        const current = await get(tx.rows.get(row.id));
        if (current.version !== row.version) throw new Feedback("资料已有更新，请重新核对双方内容。");
        const { note, ...remote } = current.conflict;
        const text = await get(tx.texts.get(row.id));
        if (keepLocal) {
            delete current.conflict;
            current.revision = remote.revision;
            current.hasFile = remote.hasFile;
            put(tx, current, text);
        } else {
            put(tx, { ...remote, cached: current.cached, changed: Date.now() }, { ...text, note });
        }
    });
    await refresh(ctx);
    await sync(ctx);
}
function saveSession(session) {
    if (session) sessionStorage.setItem(sessionKey, JSON.stringify(session));
    else sessionStorage.removeItem(sessionKey);
}
async function switchSpace(session) {
    clearTimeout(expiryTimer);
    if (session && !(session.until > Date.now())) session = null;
    if (session) expiryTimer = setTimeout(() => run(() => lockDesktop(space)), session.until - Date.now());
    if (space) {
        space.controller.abort();
        clearTimeout(space.timer);
        space.db?.close();
    }
    for (const dialog of document.querySelectorAll("dialog[open]")) dialog.close();
    const ctx = { controller: new AbortController(), session };
    space = ctx;
    saveSession(session);
    catalog = [];
    selected = null;
    clearPreview();
    $("#list").replaceChildren();
    $("#tagList").replaceChildren();
    $("#detail").replaceChildren();
    $("#editorForm").reset();
    $("#pairForm").reset();
    $("#query").value = tag = "";
    $("#heading").textContent = "全部资料";
    $("main").classList.remove("reading");
    filter = "all";
    $("#space").replaceChildren();
    $("#spaceHint").textContent = "";
    $("#summary").textContent = "";
    $("#filters").replaceChildren();
    $("#count").textContent = "";
    ctx.db = await openDB(session?.owner);
    await refresh(ctx);
    return ctx;
}
function status(ctx) {
    const session = ctx.session;
    const pending = catalog.filter(row => row.dirty || needsFile(ctx, row)).length;
    const conflicts = catalog.filter(row => row.conflict).length;
    const info = ctx.cursor;
    const state = !session ? "仅本机" : session.paused ? "已暂停" : ctx.syncing || (!info && !ctx.error) ? "同步中…" :
        conflicts ? conflicts + " 条冲突" : ctx.error ? "同步受阻" : pending ? pending + " 条待传" : "已同步";
    $("#connection span").textContent = state;
    $("#connection").title = ctx.error || "同步设置";
    $("#space").replaceChildren(icon(session ? "cloud" : "local"), session ? "手机账号资料库" : "本机资料库");
    const usage = info ? "原件 " + size(info.usedBytes) + " / " + size(info.limitBytes) : "";
    $("#usage").hidden = !info;
    if (info) {
        $("#usage").max = info.limitBytes;
        $("#usage").value = info.usedBytes;
    }
    const detail = session ? [usage, "待同步 " + pending + " 条", conflicts ? conflicts + " 条冲突需选择版本" : "",
        session.originals ? "已开启原件上传" : "仅同步目录、链接与笔记", ctx.error].filter(Boolean).join("\n") :
        "资料只存于此浏览器。清理网站数据会丢失资料，请及时导出或同步。";
    $("#spaceHint").textContent = detail;
    $("#summary").textContent = detail;
    $("#pairButton").textContent = session ? "同步设置" : "连接手机";
    $("#syncNow").disabled = !!(ctx.syncing || session?.paused);
    $("#copyLocal").disabled = !!(ctx.syncing || session?.paused);
}

function choose(next, nextTag = "") {
    filter = next;
    tag = nextTag;
    pageSize = 60;
    selected = null;
    $("main").classList.remove("reading");
    $("#list").scrollTop = 0;
    return render(space);
}
async function refresh(ctx) {
    const [rows, cursor] = await transaction(ctx.db, ["rows", "state"], "readonly", tx =>
        Promise.all([get(tx.rows.getAll()), get(tx.state.get("cursor"))]));
    assertActive(ctx);
    catalog = rows;
    ctx.cursor = cursor;
    status(ctx);
    await render(ctx);
}
function matches(row, kind) {
    if (kind === "trash") return row.deleted;
    return !row.deleted && (kind === "all" || (kind === "star" ? row.favorite : row.kind === kind));
}
function tagButton(name) {
    const node = button("# " + name, () => choose("all", name === tag ? "" : name));
    if (name === tag) node.className = "active";
    return node;
}
async function render(ctx) {
    const generation = ++rendering;
    const query = $("#query").value.trim();
    const candidates = catalog.filter(r => matches(r, filter) && (!tag || parts(r.tags).includes(tag)));
    const hits = query && await search(ctx, query, candidates);
    if (generation !== rendering || ctx !== space) return;
    const rows = hits ? candidates.filter(r => hits.has(r.id)) : candidates;
    const byName = $("#sort").value === "name";
    rows.sort((a, b) => Number(!!b.conflict) - Number(!!a.conflict) ||
        (byName ? order.compare(a.title, b.title) : b.changed - a.changed || b.revision - a.revision));
    if (!rows.some(r => r.id === selected)) selected = rows[0]?.id;
    if (!selected) $("main").classList.remove("reading");
    $("#filters").replaceChildren(...kinds.map(kind => {
        const node = button(labels[kind], () => choose(kind), kind === "all" ? "grid" : kind);
        node.append(make("small", "", catalog.filter(row => matches(row, kind)).length));
        if (filter === kind && !tag) node.className = "active";
        return node;
    }));
    const allTags = new Set(catalog.filter(r => !r.deleted).flatMap(r => parts(r.tags)));
    $("#tagSection").hidden = !allTags.size;
    $("#tagList").replaceChildren(...[...allTags].sort(order.compare).map(tagButton));
    $("#heading").textContent = tag ? "# " + tag : labels[filter];
    $("#count").textContent = rows.length;
    const blank = !rows.length;
    $("main").classList.toggle("blank", blank);
    $("#empty").hidden = !blank;
    $("#sort").hidden = blank;
    $("#catalog .actions").hidden = filter === "trash";
    $("#empty h2").textContent = query ? "没有匹配的资料" : filter === "trash" ? "回收站为空" :
        tag || filter !== "all" ? "这里还没有资料" : "把学习资料收在一起";
    $("#empty p").textContent = query ? "试试其他关键词，或切换资料分类。" :
        filter === "trash" ? "删除的资料会在这里保留，可随时恢复。" :
        "记下一个想法、收藏网页，或将文件拖到这里。";
    $("#listHint").textContent = filter === "trash" ? "回收站中的云端原件仍占用空间。" :
        "拖入文件即可保存 · 单份上限 32 MiB";
    const items = rows.slice(0, pageSize).map(row => {
        const node = button(row.title, async () => {
            selected = row.id;
            $("main").classList.add("reading");
            await render(ctx);
        });
        node.className = "row" + (row.id === selected ? " active" : "");
        const mark = make("span", "doc " + row.kind);
        mark.append(icon(row.kind));
        const caption = make("span", "caption");
        const hint = row.conflict ? "版本冲突" : ctx.session && row.dirty ? "待同步" : "";
        const description = (hits && hits.get(row.id)) || (row.kind === "file" ? size(row.size) :
            row.kind === "link" ? link(row.url)?.hostname || "链接" : "笔记");
        caption.append(make("b", "", row.title), make("small", "meta",
            [hint, description, ...parts(row.tags).map(t => "#" + t)].filter(Boolean).join("  ")));
        node.replaceChildren(mark, caption);
        if (row.favorite) {
            const star = make("span", "star");
            star.append(icon("star"));
            node.append(star);
        }
        return node;
    });
    if (rows.length > pageSize) items.push(button("加载更多", () => { pageSize += 60; return render(ctx); }, "more"));
    $("#list").replaceChildren(...items);
    $("#detail").hidden = blank;
    if (blank) {
        clearPreview();
        $("#detail").replaceChildren();
        return;
    }
    const row = rows.find(r => r.id === selected);
    const text = await read(ctx, "texts", row.id);
    if (generation !== rendering || ctx !== space) return;
    await showDetail(ctx, row, text, generation);
}

function clearPreview() {
    if (previewURL) URL.revokeObjectURL(previewURL);
    previewURL = null;
}
function download(name, blob) {
    const href = URL.createObjectURL(new Blob([blob], { type: "application/octet-stream" }));
    const a = make("a");
    a.href = href;
    a.download = name.replace(/[\\/:*?"<>|\u0000-\u001f]/g, "_");
    a.click();
    setTimeout(() => URL.revokeObjectURL(href), 60000);
}
async function fetchFile(ctx, row) {
    if (ctx.session.paused) throw new Feedback("请先恢复同步以获取原件。");
    const blob = await send(ctx, "items/" + row.id + "/file", undefined, true);
    assertActive(ctx);
    await cache(ctx, row, blob);
    await refresh(ctx);
    notify("原件已保存到当前浏览器，可离线查看或导出。");
}
async function update(ctx, row, changes) {
    await modify(ctx, row, changes);
    await refresh(ctx);
    schedule(ctx);
}
function conflictPanel(ctx, row) {
    const remote = row.conflict;
    const panel = make("section", "warning");
    panel.append(make("strong", "", "两台设备都做了修改，请选择要保留的版本"));
    const details = make("details");
    details.append(make("summary", "", "其他设备" + (remote.deleted ? "已删除" : "") + " · " + remote.title),
        [remote.favorite && "已收藏", remote.url, remote.tags, remote.note].filter(Boolean).join("\n"));
    const local = button("保留本机版本", () => resolve(ctx, row, true));
    local.id = "localWins";
    local.className = "outline";
    const remoteChoice = button("使用其他设备版本", () => resolve(ctx, row, false));
    remoteChoice.className = "outline";
    panel.append(details, local, remoteChoice);
    return panel;
}
async function showDetail(ctx, row, text, generation) {
    const article = $("#detail");
    const current = article.dataset.id === row.id;
    const toolbar = make("div", "line");
    const back = button("返回", () => $("main").classList.remove("reading"), "back", true);
    back.id = "back";
    const kind = make("span", "doc " + row.kind);
    kind.append(icon(row.kind));
    toolbar.append(back, kind, make("span", "meta", labels[row.kind] + " · " +
        (row.deleted ? "已移至回收站" : !ctx.session ? "仅本机" : row.dirty ? "待同步" : "目录已同步")));
    if (!row.deleted) {
        const star = button(row.favorite ? "取消收藏" : "收藏",
            () => update(ctx, row, { favorite: !row.favorite }), "star", true);
        if (row.favorite) star.className = "star";
        const edit = button("编辑", () => openEditor(row.kind, row, text.note), "edit", true);
        edit.id = "edit";
        toolbar.append(star, edit);
    }
    if (!row.conflict) {
        const remove = button(row.deleted ? "恢复" : "移至回收站", async () => {
            await update(ctx, row, { deleted: !row.deleted });
            notify(row.deleted ? "已恢复资料。" : "已移至回收站，可随时恢复。");
        }, row.deleted ? "restore" : "trash", !row.deleted);
        remove.id = "remove";
        toolbar.append(remove);
    }
    const heading = make("div", "heading");
    heading.append($("#cover").content.cloneNode(true), make("h2", "", row.title));
    const nodes = [toolbar, heading];
    if (row.conflict) nodes.push(conflictPanel(ctx, row));
    if (row.tags) {
        const tags = make("div", "tags");
        tags.append(...parts(row.tags).map(tagButton));
        heading.append(tags);
    }
    const address = row.url && link(row.url);
    if (address && !row.deleted) {
        const anchor = make("a", "", row.url);
        anchor.href = address.href;
        anchor.target = "_blank";
        anchor.rel = "noopener noreferrer";
        anchor.append(icon("external"));
        nodes.push(anchor);
    }
    let imageURL;
    if (row.kind === "file" && !row.deleted) {
        const panel = make("section");
        const detail = row.hasFile ? (row.cached ? "原件已同步" : "原件在云端") :
            (row.cached ? "原件仅在本机" : "原件在其他设备，请在来源设备开启原件上传");
        panel.append(make("strong", "", row.fileName), make("p", "", size(row.size) + " · " + detail));
        if (row.cached) {
            panel.append(button("另存原件", async () => {
                const blob = await read(ctx, "files", row.sha256);
                assertActive(ctx);
                if (!blob) throw new Feedback("原件缺失，请重新导入。");
                download(row.fileName, blob);
            }, "download"));
        } else if (row.hasFile) {
            panel.append(button("下载到本机", () => fetchFile(ctx, row), "download"));
        }
        nodes.push(panel);
        const extension = row.fileName.split(".").pop().toLowerCase();
        if (row.cached && ["jpg", "jpeg", "png", "webp", "gif"].includes(extension)) {
            const blob = await read(ctx, "files", row.sha256);
            if (generation !== rendering || ctx !== space) return;
            const image = make("img");
            image.alt = row.title;
            imageURL = URL.createObjectURL(new Blob([blob], {type: "image/" + (extension === "jpg" ? "jpeg" : extension)}));
            image.src = imageURL;
            nodes.push(image);
        }
    }
    if (text.note) nodes.push(make("div", "body", text.note));
    if (text.body) {
        nodes.push(make("hr"), make("h3", "", "文件正文 · 最多索引前 25.6 万字符，预览前 2 万字符"),
            make("div", "body", text.body.slice(0, 20000)));
    }
    if (row.kind !== "file" && !row.deleted) {
        nodes.push(make("hr"), button("导出文本", () => download(row.title + ".txt",
            new Blob([[row.title, row.url, row.tags, text.note].filter(Boolean).join("\n\n")])), "download"));
    }
    clearPreview();
    previewURL = imageURL;
    article.replaceChildren(...nodes);
    article.dataset.id = row.id;
    if (!current) article.scrollTop = 0;
}
async function reveal(ctx, row) {
    assertActive(ctx);
    selected = row.id;
    filter = row.deleted ? "trash" : "all";
    tag = $("#query").value = "";
    $("main").classList.add("reading");
    $("#list").scrollTop = 0;
    await refresh(ctx);
    schedule(ctx);
}
function openEditor(kind, row, note = "") {
    editor = { ctx: space, row: row || fresh(kind) };
    $("#editor h2").textContent = (row ? "编辑" : "新增") + labels[kind];
    $("#urlField").hidden = kind !== "link";
    $("#url").required = kind === "link";
    $("#url").value = row?.url || "";
    $("#title").value = row?.title || "";
    $("#title").placeholder = kind === "note" ? "可留空，默认用第一行" : kind === "link" ? "可留空，默认用网站名" : "标题";
    $("#noteField span").textContent = kind === "note" ? "笔记" : "备注";
    $("#note").value = note;
    $("#tags").value = row?.tags || "";
    $("#editor").showModal();
    $(kind === "link" ? "#url" : "#title").focus();
}
async function save() {
    const { ctx, row } = editor;
    assertActive(ctx);
    const address = row.kind === "link" ? $("#url").value.trim() : "";
    const url = link(address);
    if (row.kind === "link" && !url) throw new Feedback("请输入不带账号密码的 http 或 https 网址。");
    const note = $("#note").value;
    const title = ($("#title").value.trim() || url?.hostname || note.trim().split("\n")[0]).slice(0, 200);
    if (!title) throw new Feedback("请输入标题或笔记内容。");
    const tags = parts($("#tags").value).join(" ");
    const saved = await modify(ctx, row, { title, url: address, tags }, note);
    assertActive(ctx);
    if (saved.id !== row.id) throw new Feedback("此链接已在" + (saved.deleted ? "回收站" : "资料库") + "中，请编辑已有资料。");
    $("#editor").close();
    await reveal(ctx, saved);
}

function settings() {
    const { session } = space;
    $("#pairForm").hidden = !!session;
    $("#paired").hidden = !session;
    $("#settings h2").textContent = session ? "同步设置" : "连接手机";
    $("#uploadFiles").checked = !!session?.originals;
    $("#pause").textContent = session?.paused ? "恢复同步" : "暂停同步";
    $("#settings").showModal();
    if (!session) $("#code").focus();
}
async function pair() {
    const code = $("#code").value.replace(/[\s-]/g, "").toUpperCase();
    if (!/^[0-9A-F]{12}$/.test(code)) throw new Feedback("请输入手机上的 12 位配对码。");
    const copy = $("#includeLocal").checked;
    const until = Date.now() + 12 * 3600000;
    const { owner, token } = await send(space, "connect", { code });
    if (!owner || !token) throw new Feedback("配对失败，请重试。");
    const ctx = await switchSpace({ owner, token, until, originals: false, paused: false });
    await sync(ctx, copy);
    const draft = drafts.get(owner);
    if (ctx === space && draft) {
        drafts.delete(owner);
        const original = catalog.find(row => row.id === draft.row.id);
        if (original?.version === draft.row.version) {
            openEditor(draft.row.kind, { ...draft.row, title: draft.title, url: draft.url, tags: draft.tags }, draft.note);
        } else {
            openEditor("note", null, [draft.url, draft.note].filter(Boolean).join("\n"));
            $("#title").value = draft.title;
            $("#tags").value = draft.tags;
            notify("原资料已有更新，已将未保存的编辑放进新笔记。");
        }
    }
}
async function preferences(changes) {
    $("#settings").close();
    const old = space;
    old.controller.abort();
    clearTimeout(old.timer);
    const session = { ...old.session, ...changes };
    saveSession(session);
    const ctx = { controller: new AbortController(), db: old.db, cursor: old.cursor, session };
    space = ctx;
    status(ctx);
    await refresh(ctx);
    if (!session.paused) await sync(ctx);
}
async function disconnect() {
    const { token } = space.session;
    await switchSpace(null);
    const response = await fetch(api + "disconnect", {
        method: "POST", headers: { Authorization: "Bearer " + token },
        redirect: "error", cache: "no-store"
    }).catch(() => null);
    if (!response?.ok && response?.status !== 401) {
        notify("本机已断开，服务器未确认，请在手机上撤销电脑授权。");
    }
}
function submit(selector, action) {
    $(selector).onsubmit = event => {
        event.preventDefault();
        const submitter = event.submitter;
        if (submitter) submitter.disabled = true;
        run(action).finally(() => { if (submitter) submitter.disabled = false; });
    };
}
function bind() {
    $("#addNote").onclick = () => openEditor("note");
    $("#addLink").onclick = () => openEditor("link");
    $("#addFile").onclick = () => $("#files").click();
    $("#files").onchange = event => {
        const files = Array.from(event.target.files);
        event.target.value = "";
        run(() => importFiles(files));
    };
    document.ondragover = event => {
        if (event.dataTransfer.types.includes("Files")) {
            event.preventDefault();
            $("#drop").hidden = !!$("dialog[open]");
        }
    };
    document.ondragleave = event => { if (!event.relatedTarget) $("#drop").hidden = true; };
    document.ondrop = event => {
        event.preventDefault();
        $("#drop").hidden = true;
        if (!$("dialog[open]")) run(() => importFiles(Array.from(event.dataTransfer.files)));
    };
    document.onkeydown = event => {
        if ($("dialog[open]") || event.target.tagName === "INPUT") return;
        if (event.key === "/") { event.preventDefault(); $("#query").focus(); }
    };
    $("#query").oninput = () => {
        clearTimeout(searchTimer);
        searchTimer = setTimeout(() => run(() => choose(filter, tag)), 120);
    };
    $("#sort").onchange = () => run(() => render(space));
    for (const btn of document.querySelectorAll(".close")) btn.onclick = () => btn.closest("dialog").close();
    for (const dialog of document.querySelectorAll("dialog")) {
        dialog.onclose = () => {
            if (dialog === $("#editor")) editor = null;
            if (dialog.contains($("#notice"))) $("#notice").hidden = true;
        };
    }
    submit("#editorForm", save);
    submit("#pairForm", pair);
    $("#connection").onclick = $("#pairButton").onclick = settings;
    $("#syncNow").onclick = () => {
        $("#settings").close();
        run(() => sync());
    };
    $("#apply").onclick = () => run(() => preferences({ originals: $("#uploadFiles").checked }));
    $("#pause").onclick = () => run(() => preferences({ paused: !space.session.paused }));
    $("#disconnect").onclick = () => run(disconnect);
    $("#copyLocal").onclick = () => {
        if (confirm("将本机库中未删除的资料复制到当前账号并同步？" +
            (space.session.originals ? "原件也将上传。" : "原件留在本机。"))) {
            $("#settings").close();
            run(() => sync(space, true));
        }
    };
    const resume = () => run(() => expired(space) ? lockDesktop(space) :
        space.session && !space.session.paused ? sync() : refresh(space));
    window.ononline = resume;
    document.onvisibilitychange = () => { if (!document.hidden) resume(); };
    setInterval(() => { if (!document.hidden && space.session) run(() => sync()); }, 30000);
}
run(async () => {
    if (!window.isSecureContext || !window.indexedDB || !crypto.randomUUID) {
        throw new Feedback("请用支持本地存储的现代浏览器，通过受信任的 HTTPS 访问知识库。");
    }
    const ctx = await switchSpace(JSON.parse(sessionStorage.getItem(sessionKey) || "null"));
    bind();
    if ("serviceWorker" in navigator) {
        navigator.serviceWorker.register("/library/sw.js", { scope: "/library/", updateViaCache: "none" })
            .catch(() => { $("#listHint").title = "离线页面准备失败，重开时需联网。"; });
    }
    await sync(ctx);
});
