-- 不修改已创建轮次及其答案。含义发生变化的题使用新编号。
ALTER TABLE friendship.answer ADD COLUMN important jsonb NOT NULL DEFAULT '[]'
    CHECK(jsonb_typeof(important)='array' AND jsonb_array_length(important)<=2);
ALTER TABLE friendship.registration ADD COLUMN seen boolean NOT NULL DEFAULT false;
CREATE INDEX registration_history ON friendship.registration(account,round_id DESC);

UPDATE friendship.settings SET config=config || jsonb_build_object(
    'version',(config->>'version')::int+1,
    'questionVersion',(config->>'version')::int+1,
    'items',$items$[
    {"id":"q1","dimension":"values","scoring":"category","group":"认识一下","core":true,"text":"你最期待从一段友情里获得什么？","options":["稳定陪伴","共同成长","新鲜体验"]},
    {"id":"q2","dimension":"communication","scoring":"complement","group":"认识一下","core":true,"text":"和朋友聊天时，你更喜欢？","options":["主动分享","耐心倾听","两者都喜欢"]},
    {"id":"q3","dimension":"expectations","scoring":"ordered","group":"认识一下","core":true,"text":"多久联系一次让你觉得舒服？","options":["偶尔聊聊","每周几次","每天分享"]},
    {"id":"q4","dimension":"pace","scoring":"ordered","group":"认识一下","core":true,"text":"周末约出去玩，你习惯怎么安排？","options":["到时候再说","大致计划一下","提前安排妥当"]},
    {"id":"q6","dimension":"values","scoring":"ordered","group":"认识一下","core":true,"text":"遇到从没尝试过的活动，你会？","options":["先了解清楚","先体验一下","直接挑战"]},
    {"id":"v2_6","dimension":"communication","scoring":"ordered","group":"认识一下","core":true,"text":"和朋友闹了点别扭，你希望？","options":["马上聊清楚","缓一会再聊","各自冷静一天"]},
    {"id":"q7","dimension":"expectations","scoring":"ordered","group":"认识一下","core":true,"text":"即使关系很好，你还需要多少个人空间？","options":["经常待在一起","适当独处","充足的独处时间"]},
    {"id":"q19","dimension":"pace","scoring":"ordered","group":"认识一下","core":true,"text":"第一次和新朋友出去，你更喜欢？","options":["两个人","三五个小伙伴","热闹的大聚会"]},
    {"id":"q14","dimension":"values","scoring":"category","group":"校园日常","core":false,"text":"突然空出一个下午，你最想？","options":["好好休息","找朋友玩","探索新地方"]},
    {"id":"q9","dimension":"pace","scoring":"category","group":"校园日常","core":false,"text":"一天中你最享受哪个时段？","options":["清晨","午后","夜晚"]},
    {"id":"q17","dimension":"values","scoring":"category","group":"校园日常","core":false,"text":"加入一个社团，你最看重什么？","options":["相处氛围","共同爱好","学习机会"]},
    {"id":"q18","dimension":"communication","scoring":"category","group":"校园日常","core":false,"text":"遇到刚认识的同学，你通常会？","options":["先听听看","从共同兴趣聊起","主动找话题"]},
    {"id":"q11","dimension":"expectations","scoring":"category","group":"校园日常","core":false,"text":"你喜欢和好朋友一起做什么？","options":["分享日常","一起体验新事物","深入交流"]},
    {"id":"v2_14","dimension":"communication","scoring":"ordered","group":"校园日常","core":false,"text":"两个人沿着海边散步，怎样最舒服？","options":["安静地走","聊一阵停一阵","一路聊个不停"]},
    {"id":"q5","dimension":"communication","scoring":"category","group":"遇到事情时","core":false,"text":"朋友说今天过得很糟，你首先会？","options":["陪在身边","问问对方需要什么","一起想办法"]},
    {"id":"q10","dimension":"values","scoring":"category","group":"遇到事情时","core":false,"text":"对一件事看法完全不同，你更希望？","options":["保留各自观点","交换彼此的理由","一起寻找答案"]},
    {"id":"q13","dimension":"communication","scoring":"category","group":"遇到事情时","core":false,"text":"收到朋友发来的一大段消息，你喜欢？","options":["分段回复","想好再认真回复","找机会当面聊"]},
    {"id":"q16","dimension":"expectations","scoring":"category","group":"遇到事情时","core":false,"text":"自己遇到挫折时，怎样最能鼓励你？","options":["听我倾诉","肯定我的努力","给我实际建议"]},
    {"id":"v2_19","dimension":"expectations","scoring":"ordered","group":"遇到事情时","core":false,"text":"发了一条不着急的消息，你希望多久收到回复？","options":["有空再回","当天回复","几小时内回复"]},
    {"id":"v2_20","dimension":"values","scoring":"category","group":"遇到事情时","core":false,"text":"朋友临时取消约定，你最在意什么？","options":["尽早告诉我","解释一下原因","主动约好下次"]},
    {"id":"q12","dimension":"pace","scoring":"ordered","group":"一起做点什么","core":false,"text":"一起准备期末考试，你喜欢怎样推进？","options":["按当天状态来","定期回顾进度","每天按计划打卡"]},
    {"id":"v2_22","dimension":"pace","scoring":"ordered","group":"一起做点什么","core":false,"text":"约朋友一起去图书馆，你更喜欢？","options":["各学各的","休息时聊聊天","经常一起讨论"]},
    {"id":"v2_23","dimension":"expectations","scoring":"ordered","group":"一起做点什么","core":false,"text":"临时想约一顿饭，提前多久比较舒服？","options":["出门前问问","提前几小时","前一天约好"]},
    {"id":"v2_24","dimension":"values","scoring":"category","group":"一起做点什么","core":false,"text":"一起参加比赛没拿到名次，你更想？","options":["去吃顿好的","一起复盘","约好下次再战"]},
    {"id":"v2_25","dimension":"communication","scoring":"complement","group":"一起做点什么","core":false,"text":"两个人出去玩，你更愿意承担什么角色？","options":["我来张罗","跟着安排","谁方便谁来"]}
    ]$items$::jsonb,
    'weeklyTopics',$topics$[["最近食堂里有什么值得推荐的菜？","热腾腾的面","刚出锅的饺子","窗口的家常菜","一份甜点"],["如果明天突然放假，你最想做什么？","睡个自然醒","和朋友去海边","逛逛书店","去打场球"],["最近单曲循环的是哪种歌？","轻快的流行歌","放松的纯音乐","熟悉的老歌","现场版摇滚"],["学校里你最喜欢哪个角落？","图书馆窗边","操场看台","海边小路","食堂靠窗那排"],["这学期有什么想找人一起完成的小目标？","学会一项运动","拍一次日出","一起备考","尝遍食堂窗口"]]$topics$::jsonb
);

-- 旧轮次按原版本读取。新轮次按仍然适用的题号继承，永远不按位置猜测。
CREATE FUNCTION friendship.saved_answers(a friendship.answer, c jsonb)
RETURNS jsonb LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE WHEN a.account IS NULL THEN '{}'::jsonb
        WHEN a.version=coalesce(c->>'questionVersion',c->>'version')::int THEN a.answers
        WHEN NOT (c ? 'questionVersion') THEN '{}'::jsonb
        ELSE coalesce((SELECT jsonb_object_agg(q->>'id',a.answers->(q->>'id'))
              FROM jsonb_array_elements(c->'items') q WHERE a.answers ? (q->>'id')), '{}'::jsonb)
    END
$$;
