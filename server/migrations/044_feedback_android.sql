ALTER TABLE management.feedback
    DROP CONSTRAINT feedback_platform_check,
    ADD CONSTRAINT feedback_platform_allowed CHECK (platform IN ('harmony', 'android'));
