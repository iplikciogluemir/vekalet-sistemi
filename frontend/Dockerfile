FROM node:26-alpine AS build
ARG BUILD_CONFIGURATION=production
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npx ng build --configuration=${BUILD_CONFIGURATION}

FROM nginxinc/nginx-unprivileged:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist/vekalet-frontend/browser /usr/share/nginx/html
EXPOSE 8080
