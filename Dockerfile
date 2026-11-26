# 构建阶段包含 Maven/JDK：编译源码并生成可执行 JAR。
FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY src ./src
# Maven 仓库作为构建缓存复用，修改源码后无需重新下载全部依赖。
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp package

# 运行阶段只保留 Java 21 运行环境与 JAR，不携带 Maven 和源码。
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S linkprobe && adduser -S linkprobe -G linkprobe
WORKDIR /app
COPY --from=build --chown=linkprobe:linkprobe /workspace/target/linkprobe.jar app.jar
# 使用普通用户运行应用；Compose 将宿主机端口映射到这里的 8080。
USER linkprobe
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70.0", "-jar", "/app/app.jar"]
