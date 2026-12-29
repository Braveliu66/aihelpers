// 只负责 CDP 中的控件操作和传回指定节点，业务解析和校验在 Rust。
(async (op, arg, fields) => {
    if (!['http://jwts.hitwh.edu.cn','https://jwts.hitwh.edu.cn'].includes(location.origin)) return 'verification';
    const text=e=>e?.innerText?.trim()??'', label=e=>e?.textContent?.replace(/\s/g,'')??'';
    const unique=xs=>xs.length===1?xs[0]:null;
    const link=(doc,n)=>unique([...doc.links].filter(a=>label(a)===n && a.getClientRects().length));
    const anchor=link(document,'个人信息');
    if(!anchor||anchor.origin!==location.origin||anchor.onclick)return 'verification';
    const f=unique([...document.querySelectorAll('iframe')].filter(e=>e.name&&e.name===anchor?.target));
    if(!f)return 'verification';
    const d=f.contentDocument;
    const click=async a=>{
        if(!a)return 'control_missing';
        const loaded=await new Promise(resolve=>{
            const done=()=>{clearTimeout(timer);resolve(true)};
            const timer=setTimeout(()=>{f.removeEventListener('load',done);resolve(false)},12000);
            f.addEventListener('load',done,{once:true});
            if(typeof a==='function')a();else a.click();
        });
        if(!loaded||f.contentDocument===d)return 'load_timeout';
        const w=f.contentDocument;
        if(!w||w.location.origin!==location.origin||w.querySelector('input[type=password]'))return 'verification';
        return true;
    };
    if(op==='open'){
        const a=link(document,arg);
        if(arg==='个人课表查询'&&!a&&![...document.links].some(e=>label(e)===arg))return 'no_schedule';
        if(!a||a.target!==f.name||a.origin!==location.origin||a.onclick)return 'menu_changed';
        return click(a);
    }
    if(!d||d.location.origin!==location.origin||d.querySelector('input[type=password]'))return 'verification';
    const select=n=>d.querySelector('select[name="'+n+'"]');
    const choose=(s,n)=>{
        if(!s||[...s.options].filter(e=>label(e)===n).length!==1)return false;
        s.selectedIndex=[...s.options].findIndex(e=>label(e)===n);
        return true;
    };
    if(op==='sub'){
        const a=link(d,arg);
        return a?.protocol==='javascript:' && a.onclick?click(a):'tab_missing';
    }
    if(op==='range'){
        const s=select('pageXnxqks'),e=select('pageXnxqjs');
        if(!choose(s,arg[0])||!choose(e,arg[1]))return 'term_unknown';
        return click(()=>e.dispatchEvent(new Event('change',{bubbles:true})));
    }
    if(op==='filter'){
        for(const [name,value] of Object.entries(arg))if(!choose(select(name),value))return 'filter_unknown';
        return click(link(d,'查询'));
    }
    if(op==='next'){
        const a=link(d,String(arg));
        return a?.protocol==='javascript:'&&a.getAttribute('href')?.includes('jump(')?click(a):'page_missing';
    }
    const tables=[...d.querySelectorAll('table')].filter(t=>t.getClientRects().length);
    const options={};
    for(const name of ['xnxq','zc','pageXnxq','pageXnxqks','pageXnxqjs','kssjd','pageZc1','pageZc2','pageXiaoqu','pageLhdm','pageCddm']){
        const s=select(name);
        if(s)options[name]=[label(s.selectedOptions[0]),[...s.options].map(label)];
    }
    const current=d.querySelector('a.cur'), pages=d.querySelector('input[name=pageCount]'),size=d.querySelector('input[name=pageSize]');
    const paged=!!(current||pages||link(d,'尾页')||link(d,'下一页'));
    if(paged&&!(current&&pages&&size))return 'pager_changed';
    const info={options,page:paged?Number(label(current)):1,pages:paged?Number(pages.value):1,size:paged?Number(size.value):0};
    if(op==='weekOptions')return info;
    if(op==='size'){
        const e=d.querySelector('#pageSize_value');
        if(!e?.getClientRects().length||!e.title.includes('每页显示条数'))return 'size_missing';
        e.value='100';
        return click(()=>e.dispatchEvent(new KeyboardEvent('keydown',{keyCode:13,bubbles:true})));
    }
    if(op==='campus'){
        const campus=select('pageXiaoqu');
        if(!choose(campus,'威海校区'))return 'campus_missing';
        campus.dispatchEvent(new Event('change',{bubbles:true}));
        for(let i=0;i<60;i++){
            const buildings=select('pageLhdm');
            if(buildings?.options.length>1)return [...buildings.options].map(label);
            await new Promise(resolve=>setTimeout(resolve,100));
        }
        return 'buildings_missing';
    }
    if(op==='rooms'){
        const t=tables[2];
        if(!t||!tables[1].querySelector('.kjs_icon01')||label(tables[1])!=='占用')return 'legend_changed';
        const data=[...t.rows].slice(2).map(r=>[text(r.cells[0]),[...r.cells].slice(1).map(c=>{
            const mark=c.firstElementChild;
            if(!mark||mark.tagName!=='DIV'||text(c))return null;
            return mark.classList.contains('kjs_icon01')?false:mark.className===''?true:null;
        })]);
        return {...info,days:[...t.rows[0].cells].slice(1).map(label),slots:[...t.rows[1].cells].slice(1).map(label),data};
    }
    if(op==='profile'){
        const row={};
        const visible=e=>e.getClientRects().length && getComputedStyle(e).visibility==='visible';
        const headers=[...d.querySelectorAll('th')].filter(visible);
        for(const key of fields){
            const nodes=headers.filter(th=>label(th)===key+'：');
            if(!nodes.length && key==='性别')continue;
            const cell=unique(nodes)?.nextElementSibling;
            if(!cell?.matches('td') || !visible(cell))return 'profile_changed';
            row[key]=text(cell);
        }
        return row;
    }
    if(op==='cet'){
        const c=unique([...d.querySelectorAll('th')].filter(e=>label(e)==='已有成绩：'))?.nextElementSibling;
        return c?.matches('td')?[text(c).replace(/\d{8,}/g,'') ]:'cet_changed';
    }
    if(op==='schedule'){
        const t=tables[1];
        if(select('zc')?.options.length===0)return 'no_schedule';
        if(t?.rows.length!==7||!select('xnxq'))return 'schedule_changed';
        const title=select('zc')&&unique([...d.querySelectorAll('div')].filter(e=>
            label(e).includes('周课表') && [...e.childNodes].some(n=>n.nodeType===3 && n.nodeValue.includes('/'))));
        return {...info,title:text(title),grid:[...t.rows].map(r=>[...r.cells].map(text))};
    }
    if(op==='summary'){
        if(tables.length!==2||paged)return 'summary_changed';
        const spans=[...tables[0].querySelectorAll('span')].filter(e=>e.nextElementSibling?.matches('span')&&label(e).endsWith('：'));
        return {...info,summary:spans.map(s=>[label(s),text(s.nextElementSibling)]),terms:[...new Set([...tables[1].rows].slice(1).map(r=>text(r.cells[0])))]};
    }
    if(op==='rows'){
        const list=[];
        for(const t of tables){
            const rows=[...t.rows];
            for(let i=0;i<rows.length;i++){
                const r=rows[i];
                if(!r.querySelector('th'))continue;
                const headers=[...r.cells].map(label);
                const idx=headers.map((h,j)=>fields.includes(h)?j:-1).filter(j=>j>=0);
                if(!idx.length)continue;
                const data=[];
                while(i+1<rows.length&&!rows[i+1].querySelector('th')){
                    const cells=rows[++i].cells;
                    if(cells.length!==headers.length)return 'row_changed';
                    data.push(idx.map(j=>text(cells[j])));
                }
                list.push({headers:idx.map(j=>headers[j]),data});
            }
        }
        return {...info,list};
    }
    return 'unknown_operation';
})(__OP__,__ARG__,__FIELDS__)
