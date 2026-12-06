FROM node:22-bookworm AS build
RUN corepack enable && corepack prepare pnpm@9.15.4 --activate
WORKDIR /build
COPY package.json pnpm-workspace.yaml pnpm-lock.yaml ./
COPY mini-ts-web-okta/package.json ./mini-ts-web-okta/
RUN pnpm install --filter mini-ts-web-okta --frozen-lockfile
COPY mini-ts-web-okta ./mini-ts-web-okta
RUN pnpm --filter mini-ts-web-okta build

FROM nginx:1.27-alpine
ARG NGINX_CONF=nginx.conf
COPY mini-ts-web-okta/${NGINX_CONF} /etc/nginx/conf.d/default.conf
COPY --from=build /build/mini-ts-web-okta/dist /usr/share/nginx/html
EXPOSE 3101
CMD ["nginx", "-g", "daemon off;"]
