FROM eclipse-temurin:17-jdk AS build
WORKDIR /app
COPY StegoGlyph.java ./
RUN javac -encoding UTF-8 StegoGlyph.java \
    && java -Dfile.encoding=UTF-8 StegoGlyph --test

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/*.class ./
COPY stegoglyph.html ./

ENV PORT=8080
EXPOSE 8080

CMD ["java", "-Dfile.encoding=UTF-8", "StegoGlyph"]
