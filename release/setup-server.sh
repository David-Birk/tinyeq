#!/bin/sh
# Einmal als root im Update-Container (Debian/Ubuntu) ausführen. Liefert /srv/tinyeq über Port 80 aus.
#   setup-server.sh "ssh-ed25519 AAAA… name"     Schlüssel, der hochladen darf
# HTTPS übernimmt ein Reverse-Proxy davor; seine Adresse steht in release/url.
set -eu
key=$1
apt-get update && apt-get install -y nginx rsync openssh-server
id tinyeq >/dev/null 2>&1 || useradd -m -s /bin/bash tinyeq
install -d -o tinyeq -g tinyeq -m 755 /srv/tinyeq
install -d -o tinyeq -g tinyeq -m 700 /home/tinyeq/.ssh
# Der Schlüssel darf nur per rsync nach /srv/tinyeq schreiben, keine Shell.
printf 'command="rrsync -wo /srv/tinyeq",restrict %s\n' "$key" > /home/tinyeq/.ssh/authorized_keys
chown tinyeq:tinyeq /home/tinyeq/.ssh/authorized_keys && chmod 600 /home/tinyeq/.ssh/authorized_keys

cat > /etc/nginx/sites-available/tinyeq <<'NGINX'
server {
    listen 80 default_server;
    listen [::]:80 default_server;
    root /srv/tinyeq;
    autoindex off;
    # Dateinamen enthalten die Version und ändern sich nie; Manifest und Skript immer frisch.
    location / { try_files $uri =404; add_header Cache-Control "no-cache"; }
    location ~ ^/tinyeq-[0-9] { try_files $uri =404; add_header Cache-Control "public, max-age=31536000, immutable"; }
}
NGINX
rm -f /etc/nginx/sites-enabled/default
ln -sf ../sites-available/tinyeq /etc/nginx/sites-enabled/tinyeq
nginx -t && systemctl enable nginx && systemctl reload-or-restart nginx
echo "Bereit. IP: $(hostname -I)"
