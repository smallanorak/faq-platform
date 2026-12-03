# 构建阶段：Maven + JDK17
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

# 先复制 POM，利用镜像层缓存加速依赖下载
COPY pom.xml .
COPY faq-platform-core/pom.xml faq-platform-core/
COPY faq-platform-tenant/pom.xml faq-platform-tenant/
COPY faq-platform-faq/pom.xml faq-platform-faq/
COPY faq-platform-filter/pom.xml faq-platform-filter/
COPY faq-platform-plugin/pom.xml faq-platform-plugin/
COPY faq-platform-plugin/memory-search/pom.xml faq-platform-plugin/memory-search/
COPY faq-platform-statistic/pom.xml faq-platform-statistic/
COPY faq-platform-admin/pom.xml faq-platform-admin/
COPY faq-platform-openapi/pom.xml faq-platform-openapi/
COPY faq-platform-importer/pom.xml faq-platform-importer/
COPY faq-platform-server/pom.xml faq-platform-server/
RUN mvn -B -q -pl faq-platform-server -am dependency:go-offline

COPY . .
RUN mvn -B -q -pl faq-platform-server -am clean package -DskipTests

# 运行阶段：仅保留 JRE
FROM eclipse-temurin:17-jre
WORKDIR /app
ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-Xms256m -Xmx512m"
COPY --from=build /build/faq-platform-server/target/faq-platform-server.jar /app/app.jar
# 分发镜像时一并带上许可文本（Apache-2.0 第 4(a) 条要求随分发提供 LICENSE）
COPY --from=build /build/LICENSE /app/LICENSE
COPY --from=build /build/NOTICE /app/NOTICE
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar"]
