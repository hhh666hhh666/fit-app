-- 仅限一次性 MySQL。收回官方镜像初始化用户时授予的全库权限，用生产清单运行两套 Flyway。
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'fit_service'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER, CREATE TEMPORARY TABLES
    ON `fit\_app`.* TO 'fit_service'@'%';
