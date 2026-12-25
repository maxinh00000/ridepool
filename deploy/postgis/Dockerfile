# PostGIS on the official multi-arch postgres image. The postgis/postgis images are amd64-only,
# and Oracle Cloud's free VMs are arm64. The postgres image already has the PGDG apt repository.
FROM postgres:17-bookworm
RUN apt-get update \
 && apt-get install -y --no-install-recommends postgresql-17-postgis-3 \
 && rm -rf /var/lib/apt/lists/*
