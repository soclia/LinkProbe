# LinkProbe

## 项目介绍

基于 **Java 21 + Spring Boot + PostgreSQL** 的 TCP 端口探测服务，支持 IP 和域名、批量异步探测、结果查询、令牌桶限流，以及任务持久化和异常恢复。

## Docker 部署

准备好 Git、Docker 和 Docker Compose，执行：

```sh
git clone https://github.com/soclia/LinkProbe.git
cd LinkProbe
docker compose up -d --build --wait
```

首次启动会自动构建应用镜像、启动 PostgreSQL 并创建数据库表，无需手动安装 Java 和数据库。

**前端访问地址：[http://localhost:8080](http://localhost:8080)**
