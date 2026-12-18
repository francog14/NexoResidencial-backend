FROM node:24-alpine AS build
WORKDIR /app
COPY package*.json ./
RUN npm ci
COPY . .
RUN npm run build && cp -R dist/*/browser /site

FROM nginx:stable-alpine
COPY --from=build /site /usr/share/nginx/html
