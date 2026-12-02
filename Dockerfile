FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY src/ src/
RUN javac -d build src/*.java

FROM eclipse-temurin:21-jre
WORKDIR /app
ADD https://repo.maven.apache.org/maven2/org/xerial/sqlite-jdbc/3.50.3.0/sqlite-jdbc-3.50.3.0.jar /app/lib/sqlite.jar
COPY --from=build /app/build build/
COPY web/ web/
COPY data/ data/
RUN gzip -dc data/uci-activity.csv.gz > data/uci-activity.csv
RUN mkdir -p /app/runtime && chown 10001:10001 /app/runtime && chmod a+r /app/lib/sqlite.jar
USER 10001:10001
ENV INVENTORY_PUBLIC_DEMO=true INVENTORY_DB_URL=jdbc:sqlite:/app/runtime/inventory.db
EXPOSE 8080
CMD ["java","-cp","build:lib/*","Main"]
