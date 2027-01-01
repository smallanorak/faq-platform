# 构建阶段：Maven + JDK17
FROM maven:3.10.2-eclipse-temurin-27 AS build
WORKDIR /build

# 镜像里的 Maven 没有镜像源配置，直接走中央仓库在国内会逐个依赖超时。
# 这份 settings 把 central 指向阿里云，随构建上下文一起进镜像。
COPY docker/maven-settings.xml /root/.m2/settings.xml

# 先复制 POM，利用镜像层缓存加速依赖下载
COPY pom.xml .
COPY faq-platform-core/pom.xml faq-platform-core/
COPY faq-platform-tenant/pom.xml faq-platform-tenant/
COPY faq-platform-account/pom.xml faq-platform-account/
COPY faq-platform-faq/pom.xml faq-platform-faq/
COPY faq-platform-filter/pom.xml faq-platform-filter/
COPY faq-platform-plugin/pom.xml faq-platform-plugin/
COPY faq-platform-plugin/memory-search/pom.xml faq-platform-plugin/memory-search/
COPY faq-platform-plugin/es-search/pom.xml faq-platform-plugin/es-search/
COPY faq-platform-plugin/vector-search/pom.xml faq-platform-plugin/vector-search/
COPY faq-platform-plugin/llm-openai/pom.xml faq-platform-plugin/llm-openai/
COPY faq-platform-plugin/rerank-openai/pom.xml faq-platform-plugin/rerank-openai/
COPY faq-platform-statistic/pom.xml faq-platform-statistic/
COPY faq-platform-admin/pom.xml faq-platform-admin/
COPY faq-platform-openapi/pom.xml faq-platform-openapi/
COPY faq-platform-billing/pom.xml faq-platform-billing/
COPY faq-platform-server/pom.xml faq-platform-server/
RUN mvn -B -q -pl faq-platform-server -am dependency:go-offline

COPY . .
RUN mvn -B -q -pl faq-platform-server -am clean package -DskipTests

# 运行阶段：仅保留 JRE
FROM eclipse-temurin:17-jre
WORKDIR /app

# 非 root 运行：容器逃逸后的影响面从"整机"缩到"一个无家目录的系统用户"。
# curl 只服务 HEALTHCHECK；装完立刻清 apt 索引，避免把包缓存打进镜像。
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 10001 faq \
    && useradd --system --uid 10001 --gid faq --no-create-home --shell /usr/sbin/nologin faq

ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-Xms256m -Xmx512m"
COPY --from=build /build/faq-platform-server/target/faq-platform-server.jar /app/app.jar
# 分发镜像时一并带上许可文本：MIT 要求随分发保留版权声明与许可副本
COPY --from=build /build/LICENSE /app/LICENSE
COPY --from=build /build/NOTICE /app/NOTICE
RUN chown -R faq:faq /app

USER 10001:10001
EXPOSE 8080 8081
# 只探端口与进程存活；K8s 用 /actuator/health/readiness 区分"能接流量"与"还活着"
# Actuator 在独立管理端口，默认只监听容器内回环
HEALTHCHECK --interval=30s --timeout=3s --start-period=40s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8081/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar"]
