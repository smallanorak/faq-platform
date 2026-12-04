-- V11: WebHook 投递加占用锁
--
-- 多副本部署时所有实例都会扫到同一批 PENDING 记录。投递前先用
-- UPDATE ... WHERE status = 'PENDING' 抢占成 SENDING，受影响行数为 1 才发送，
-- 其余实例直接跳过，从而消除重复投递。
--
-- locked_at 记录占用时刻：实例崩溃会留下永远 SENDING 的记录，调度任务按租约
-- 把超过期限的占用回收成 PENDING，否则这条事件就再也不会被投递。

ALTER TABLE webhook_delivery
    MODIFY COLUMN status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        COMMENT 'PENDING/SENDING/SUCCESS/FAILED';

ALTER TABLE webhook_delivery
    ADD COLUMN locked_at TIMESTAMP NULL COMMENT '占用时刻，SENDING 时写入，用于回收僵尸记录' AFTER status;

-- 回收查询走 (status, locked_at)：SENDING 是少数状态，索引能把扫描面压到这些行
ALTER TABLE webhook_delivery
    ADD KEY idx_delivery_locked (status, locked_at);
