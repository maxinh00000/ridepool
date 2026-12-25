#!/usr/bin/env sh
# Nightly database dump, keeping the last 14. Install with:  crontab -e
#   30 3 * * * /opt/ridepool/backup.sh >> /opt/ridepool/backups/backup.log 2>&1
set -eu
cd "$(dirname "$0")"
mkdir -p backups
stamp=$(date -u +%Y%m%dT%H%M%SZ)
docker compose -f docker-compose.prod.yml exec -T postgres \
  pg_dump -U ridepool -d ridepool --format=custom --file="/backups/ridepool-$stamp.dump"
ls -1t backups/ridepool-*.dump | tail -n +15 | xargs -r rm --
echo "$stamp ok"
