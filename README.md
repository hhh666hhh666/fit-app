# fit-app

个人训练与健康记录应用，支持力量和有氧训练、计划编排、饮食、身体档案与日记。数据保存在自有服务器。移动端使用 Android WebView 壳，桌面可直接打开 H5。功能边界见[产品范围](docs/requirements/scope.md)。

## 本地启动

准备 JDK 21、Maven 3.9 以上、Node.js 22 和带 Compose 的 Docker。以下各组命令从仓库根目录开始，后端与前端分别使用独立终端。

### 1. 配置并启动 MySQL

首次使用时，若根目录没有 `.env`，按[示例](.env.example)创建。使用独立的随机数据库密码，确保 `MYSQL_ROOT_PASSWORD` 和 `SPRING_DATASOURCE_PASSWORD` 一致。将 `FITAPP_JWT_SECRET` 设为至少 32 字节的随机值。禁止提交 `.env`。

核对 `MYSQL_PORT` 与[后端连接地址](backend/src/main/resources/application.yml)。使用示例配置时，数据库映射到本机 3307 端口。

```bash
docker compose -f docker-compose.dev.yml up -d
docker compose -f docker-compose.dev.yml ps
```

等待 MySQL 状态为 `healthy` 再启动后端。

### 2. 启动后端

Maven 不自动读取根目录的 `.env`。先按[配置说明](docs/operations/configuration.md)在仓库根目录将变量加载到当前终端，再进入后端目录启动服务。

```bash
cd backend
mvn -B -ntp spring-boot:run
```

默认监听 8083 端口。若数据库拒绝连接，先检查当前进程的端口和密码配置。

### 3. 启动用户前端

```bash
cd frontend
npm ci
npm run dev:h5
```

打开 [H5 登录页](http://127.0.0.1:5175/)，注册并登录本地账号，确认能进入首页。开发服务器将 API 请求代理到后端。

### 4. 按需启动管理端

按[部署手册](deploy/README.md)为本地账号授予管理员权限，再运行以下命令并打开[管理端](http://127.0.0.1:5176/admin/)。

```bash
cd admin
npm ci
npm run dev
```

## 开发与发布

- [Fit App Native](android-native/README.md)是独立的 Kotlin 和 Jetpack Compose 客户端，支持 Android 8.0 及以上。安装、测试和真机验收见工程说明。
- [Android 壳](android-shell/README.md)优先加载本地产物，后台获取更新。仅在本地和安装包均无可用产物时回退到线上地址。
- [文档地图](docs/README.md)汇总设计与运维入口。提交改动前阅读[贡献指南](docs/development/contributing.md)与[测试说明](docs/testing/README.md)。
- [持续集成](.github/workflows/ci.yml)验证提交。[发布流水线](.github/workflows/release.yml)由版本标签触发，部署、备份和回滚见[部署手册](deploy/README.md)。
