# Java 版後端的容器設定（Render 部署用）
# 建置時的工作目錄是專案根目錄，因為需要 extension/card.js：
#   docker build -f backend-java/Dockerfile .

# ---------- 第一階段：編譯並打包成 jar ----------
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src/backend-java
COPY extension/card.js /src/extension/card.js
# 先只複製 Maven 設定並下載套件：程式碼改了但套件沒變時，這一步可以沿用快取
COPY backend-java/mvnw backend-java/pom.xml ./
COPY backend-java/.mvn .mvn
RUN sed -i 's/\r$//' mvnw && sh mvnw -q -B dependency:go-offline
COPY backend-java/src src
RUN sh mvnw -q -B -DskipTests package && cp target/*.jar /app.jar

# ---------- 第二階段：只放執行需要的東西 ----------
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app.jar app.jar
# Render 免費方案只有 512 MB 記憶體：限制 Java 使用的比例，並用較省記憶體的回收方式
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -Xss512k"
EXPOSE 8000
CMD ["java", "-jar", "app.jar"]
