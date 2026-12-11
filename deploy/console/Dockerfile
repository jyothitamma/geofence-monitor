# Console: static files served by nginx. The console is built before (console/npm run build).
# nginx 1.27.5 (alpine), pinned by digest.
FROM nginx:1.27-alpine@sha256:65645c7bb6a0661892a8b03b89d0743208a18dd2f3f17a54ef4b76fb8e2f2a10
COPY deploy/console/nginx.conf /etc/nginx/conf.d/default.conf
COPY console/dist/ /usr/share/nginx/html/
