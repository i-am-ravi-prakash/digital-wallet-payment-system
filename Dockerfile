FROM eclipse-temurin:21.0.11_10-jre
ARG MODULE
COPY ${MODULE}/target/${MODULE}-0.1.0.jar /application.jar
USER 10001
ENTRYPOINT ["java","-XX:ActiveProcessorCount=2","-XX:+UseSerialGC","-Xmx256m","-jar","/application.jar"]
