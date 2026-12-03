-- ============================================================
-- 演示数据：租户 demo + 接入应用 demo-app + 三条 FAQ
-- 与 application.yml 中 faq.openapi.apps / tenant-id 保持一致
-- ============================================================

INSERT INTO tenant (id, code, name, isolation, status, max_faq, max_qps)
VALUES (1, 'demo', '演示租户', 'ROW', 'ENABLED', 5000, 20);

INSERT INTO tenant_app (id, tenant_id, app_id, app_secret, name, status)
VALUES (1, 1, 'demo-app', 'demo-secret-please-change', '演示应用', 'ENABLED');

INSERT INTO faq_category (id, tenant_id, parent_id, name, sort_no)
VALUES (1, 1, NULL, '账号与权限', 10),
       (2, 1, NULL, '客户端', 20),
       (3, 1, NULL, '财务报销', 30);

INSERT INTO faq_item (id, tenant_id, category_id, question, question_hash, answer, answer_type, tags, weight, status)
VALUES (1, 1, 1, '如何申请账号',
        '1e5dc3cc143d591687ce746aa5493b0fbea5cfc73c82ca955daa34f96195c337',
        '请在 OA 系统「账号申请」页面提交工单，填写所属部门与上级审批人，通常 1 个工作日内开通。',
        'TEXT', '账号,权限', 10, 'PUBLISHED'),
       (2, 1, 2, '系统支持哪些浏览器',
        'ebfeb3f9d3f223d6488cb74382aae81eb651825c7e7b463054b53a56523bb957',
        '推荐使用 Chrome 100+、Edge 100+ 或 Firefox 100+。IE 浏览器已不再支持。',
        'TEXT', '浏览器,兼容性', 0, 'PUBLISHED'),
       (3, 1, 3, '报销流程是什么样',
        'b8cb80df6f9ec7085bfd1d368f52d6a1b701d898d2346efcf0606f6fd23784a1',
        '在财务系统提交报销单并上传发票 → 直属上级审批 → 财务复核 → 每周五统一打款。',
        'TEXT', '报销,财务', 0, 'PUBLISHED');

INSERT INTO faq_synonym (tenant_id, faq_id, synonym, sort_no)
VALUES (1, 1, '怎么开通账号', 0),
       (1, 1, '账号怎么申请', 1),
       (1, 2, '浏览器兼容性怎么样', 0),
       (1, 2, '支持IE吗', 1),
       (1, 3, '报销怎么走流程', 0),
       (1, 3, '怎么报销', 1);
