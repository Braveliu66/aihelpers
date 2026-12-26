-- 保留旧轮次与会话 ID。单选约束落在本人确认的那张卡上。
ALTER TABLE friendship.match_member DROP CONSTRAINT match_member_pkey,
    ADD PRIMARY KEY (round_id, account, match_id);
CREATE UNIQUE INDEX one_weekly_choice ON friendship.match_member(round_id, account)
    WHERE decision='accept';
CREATE UNIQUE INDEX one_weekly_pair ON friendship.match(round_id, a, b);

-- 两人中任一方已互选，就不再提供同轮的其他卡。解除关系也不重开选择。
CREATE VIEW friendship.available_match AS
SELECT m.* FROM friendship.match m
WHERE NOT m.void AND NOT EXISTS (
    SELECT FROM friendship.match_member mm
    JOIN friendship.relationship r ON r.id=mm.match_id
    WHERE mm.round_id=m.round_id AND mm.account IN (m.a,m.b) AND mm.match_id<>m.id
);
