-- 旧设备保留审核权限，只有明确绑定超级管理员账号后才能查看反馈。
CREATE TABLE management.mobile_admin (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    name text NOT NULL UNIQUE CHECK (length(name) BETWEEN 1 AND 40),
    role text NOT NULL DEFAULT 'admin' CHECK (role IN ('admin', 'super_admin'))
);
CREATE UNIQUE INDEX mobile_admin_one_super ON management.mobile_admin(role) WHERE role='super_admin';
ALTER TABLE management.review_device ADD COLUMN admin_id uuid REFERENCES management.mobile_admin(id);

CREATE TABLE management.feedback_read (
    device uuid NOT NULL REFERENCES management.review_device ON DELETE CASCADE,
    feedback uuid NOT NULL REFERENCES management.feedback ON DELETE CASCADE,
    PRIMARY KEY (device, feedback)
);
CREATE INDEX ON management.feedback_read(feedback);

-- 复用审核通知。载荷为空，连接收到提示后重新核验设备、角色与未读数。
CREATE TRIGGER review_changed AFTER INSERT OR DELETE ON management.feedback
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR DELETE ON management.feedback_read
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_admin_changed AFTER UPDATE OF admin_id OR DELETE ON management.review_device
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER UPDATE OF role ON management.mobile_admin
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
