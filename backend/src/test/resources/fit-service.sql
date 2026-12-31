-- 仅限一次性 MySQL。收回官方镜像初始化用户时授予的全库权限，用生产清单运行两套 Flyway。
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'fit_service'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER, CREATE TEMPORARY TABLES
    ON `fit\_app`.* TO 'fit_service'@'%';

-- 专项验收在一次性数据库独立运行迁移，再撤销上面的旧授权，逐表应用运行清单。
CREATE USER 'fit_migration'@'%' IDENTIFIED BY 'test';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER, CREATE TEMPORARY TABLES
    ON `fit\_app`.* TO 'fit_migration'@'%';
CREATE USER 'fit_admission'@'%' IDENTIFIED BY 'test';
