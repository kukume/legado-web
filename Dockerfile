# 前端、后端两个构建阶段固定在构建机的原生平台上运行（产物与平台无关），
# 构建多平台镜像时只有最后的运行镜像按目标平台生成，不用在模拟环境里跑 npm 和 Gradle

# ---------- 前端 ----------
FROM --platform=$BUILDPLATFORM node:26-alpine AS web
WORKDIR /web
COPY web/package.json web/package-lock.json* ./
RUN npm install --no-audit --no-fund
COPY web/ ./
RUN chmod -R a+x node_modules/.bin || true
RUN npm run build:fast

# ---------- 后端 ----------
FROM --platform=$BUILDPLATFORM gradle:9-jdk25 AS server
WORKDIR /src
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
# 依赖版本目录（libs.versions.toml）
COPY gradle/libs.versions.toml ./gradle/
COPY server ./server
COPY --from=web /web/dist ./server/src/main/resources/static
# 下载依赖偶尔会因为网络问题失败：最多试 3 次，已经下载好的不会重新下载
RUN for i in 1 2 3; do \
        gradle :server:buildFatJar --no-daemon -q --stacktrace && exit 0; \
        echo "构建失败（第 $i 次）"; sleep 10; \
    done; exit 1

# ---------- 运行 ----------
FROM eclipse-temurin:25-jre
# 镜像里不带浏览器：webView:true 的书源、远程浏览器需要浏览器时，另外启动一个浏览器容器，
# 在后台“系统设置”中填写它的调试地址（见 docker-compose.yml 中的 browser 服务）
WORKDIR /app
COPY --from=server /src/server/build/libs/legado-web.jar /app/legado-web.jar
# 启动脚本：以 root 启动时修正数据目录的所有者，再切换成普通用户（PUID / PGID，默认 1000）运行服务。
# 去掉可能混入的 Windows 换行符（在 Windows 上检出时），否则脚本无法执行
COPY docker/entrypoint.sh /app/entrypoint.sh
RUN sed -i 's/\r$//' /app/entrypoint.sh && chmod 755 /app/entrypoint.sh \
    && mkdir -p /data && chown 1000:1000 /data
ENV LEGADO_DATA_DIR=/data \
    PORT=8080 \
    PUID=1000 \
    PGID=1000
# 检查更新用：构建时间（GitHub Actions 传入的 SOURCE_DATE_EPOCH，与镜像的 created 相同）和镜像名。
# 本地构建不传时为空，服务显示为开发版，不检查更新
ARG SOURCE_DATE_EPOCH
ARG LEGADO_IMAGE
ENV LEGADO_BUILD_TIME=${SOURCE_DATE_EPOCH} \
    LEGADO_IMAGE=${LEGADO_IMAGE}
VOLUME /data
EXPOSE 8080
ENTRYPOINT ["/app/entrypoint.sh"]
# 单个小服务用 SerialGC、初始堆设小：比默认的 G1 少占约 30% 内存，速度没有明显差别。
# 内存不足时直接退出，由 restart: unless-stopped 重启，不在半坏的状态下继续运行
CMD ["java", "-XX:+UseSerialGC", "-Xms32m", "-Xmx512m", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/legado-web.jar"]
