FROM mcr.microsoft.com/playwright:v1.64.0-noble
RUN corepack enable && corepack prepare pnpm@9.15.0 --activate
WORKDIR /opt/mini
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
COPY mini-ts-lib-price ./mini-ts-lib-price
COPY mini-ts-web-react ./mini-ts-web-react
COPY mini-ts-web-vue ./mini-ts-web-vue
COPY polyglot/browser ./polyglot/browser
RUN pnpm install --frozen-lockfile
