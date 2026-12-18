FROM mcr.microsoft.com/playwright:v1.50.0-noble

WORKDIR /app
COPY package.json ./
RUN npm install --omit=dev
COPY src ./src

USER pwuser
EXPOSE 8090
CMD ["node", "src/runner.mjs"]
