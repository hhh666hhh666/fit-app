GRANT SELECT (`auth_epoch`, `grant_id`) ON `fit_app`.`native_update_grant` TO `fit_audience`@`%`;
GRANT SELECT, DELETE ON `fit_app`.`native_update_grant` TO `fit_recovery`@`%`;
