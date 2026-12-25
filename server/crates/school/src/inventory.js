(async () => {
    if (!['http://jwts.hitwh.edu.cn','https://jwts.hitwh.edu.cn'].includes(location.origin)) return 'unknown_origin';
    const root=[...document.links].find(e=>e.innerText.trim()==='学分绩查询').closest('span').parentElement;
    const groups=[...root.children].filter(g=>g.firstElementChild.textContent.replace(/\s/g,'')==='__GROUP__');
    if(groups.length!==1) return 'check_group';
    const links=[...groups[0].querySelectorAll('a')].filter(a=>a.textContent.replace(/\s/g,'')==='__LABEL__');
    if(links.length!==1) return 'check_link';
    const a=links[0],f=document.querySelector('iframe');
    if(!a.target||a.target!==f.name||a.origin!==location.origin||a.onclick) return 'check_target';
    const section='__SECTION__';
    // 只读取本次点击后的同源子页面。超时直接停止，不重放操作。
    const navigate=target=>new Promise(resolve=>{
        const previous=f.contentDocument;
        const finish=ok=>{
            clearTimeout(timer);
            f.removeEventListener('load',onLoad);
            resolve(ok);
        };
        const onLoad=()=>finish(!!f.contentDocument && f.contentDocument!==previous);
        const timer=setTimeout(()=>finish(false),8000);
        f.addEventListener('load',onLoad,{once:true});
        target.click();
    });
    if(!section||section==='期末成绩查询'){
        // 期中结果会替换整个成绩导航，访问期末前需重新打开父页。
        if(!await navigate(a))return 'timeout';
    }
    if(section){
        const doc=f.contentDocument;
        if(!doc||doc.location.origin!==location.origin)return 'unknown_origin';
        const matches=[...doc.links].filter(e=>e.textContent.replace(/\s/g,'')===section &&
            e.getClientRects().length && e.protocol==='javascript:' && e.onclick);
        if(matches.length!==1)return 'check_section';
        if(!await navigate(matches[0]))return 'timeout';
    }
    const d=f.contentDocument;
    if(!d||d.location.origin!==location.origin)return 'unknown_origin';
    if(d.querySelector('input[type=password]'))return 'auth_required';
    const docs=[d,...[...d.querySelectorAll('iframe')].filter(e=>e.getClientRects().length).map(e=>e.contentDocument).filter(e=>e?.location.origin===location.origin)];
    const all=css=>docs.flatMap(doc=>[...doc.querySelectorAll(css)]);
    const title=e=>e.textContent.trim().replace(/\s/g,'');
    const unique=items=>[...new Set(items)];
    // 不返回任何表单值、选项值、链接地址、数据行或自由文本。
    // 只输出已走查的结构名称。新增字段由本人在页面核对后再加入。
    const known=new Set((
        '学号 姓名 学校 校区 学院 院系 专业 专业方向 班级 年级 学籍状态 学制 学年 学期 学年学期 开课学年 开课学期 开课院系 周次 楼号 场地 '+
        '序号 课程 课程代码 课程名称 课程英文名 课程归属 课程性质 课程类别 学分 总学时 是否考试课 专业方向名称 要求模块数 模块代码 模块名称 要求门数 要求学分 是否必修 计划类型 专业人数 状态 备注 '+
        '考试地点 座位号 考试具体时间 考试时间段 考试类型 重修补考 是否及格 成绩 成绩备注 参与学分绩 补考重修标记 总成绩 最终成绩 学生成绩类别 成绩提交时间 已有成绩 学分类别 模块是否通过 '+
        '教师姓名 类型 您的综合评价 教师认定出勤率 分项评价 项目名称 项目类别 交流交换学校 要求成绩 是否允许调剂 面向年级(学制) 留学期限 离校学年学期 是否接受调剂 是否有海外经历 申请时间 院系审核状态 副书记审核状态 '+
        '项目编号 项目类型 项目级别 所属一级学科 项目负责人 项目经费 获奖等级 项目状态 类别 总评成绩 折算成绩 年度 讲座名称 地点 项目代码 指导教师 结题状态 校外指导教师 竞赛编号 竞赛名称 竞赛级别 主办单位 负责人 创业编号 公司名称 成立时间 类别名称 审核状态 论文编号 论文名称 期刊名称 发表时间 专利编号 专利名称 专利内容 操作'
    ).split(' '));
    const headers=unique(all('th,thead td').map(title).filter(s=>known.has(s)));
    const labels=unique(all('label,td,span,b,strong').filter(e=>e.children.length===0)
        .map(title).filter(s=>/[：:]$/.test(s)).map(s=>s.slice(0,-1)).filter(s=>known.has(s)));
    const paging=all('a,button,li,span').some(e=>/^(上一页|下一页|首页|末页|尾页|下页|上页)$/.test(title(e)))||
        !!all('.pagination,.pager,[class*="pagebar" i]').length;
    return JSON.stringify({headers,labels,paging,selects:all('select').length,frames:all('iframe').length,tables:all('table').length});
})()
