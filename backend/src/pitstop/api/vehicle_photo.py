"""An optional photo of the vehicle for the phone's Home screen.

The photo stays on the server: nothing ships with the code or the app, so
an owner can use a picture that isn't theirs to redistribute. Two files in
the photos volume, both needed::

    /app/data/photos/cars/<slug>.png    (or .webp / .jpg)
    /app/data/photos/cars/<slug>.json   where the wheels and hood are

See docs/vehicle-photo.md for the JSON. Without them the endpoints answer
404 and the phone draws its own car.
"""

from __future__ import annotations

import hashlib
import json
import logging
from pathlib import Path
from typing import Annotated, Literal
from uuid import UUID

import asyncpg
from fastapi import APIRouter, Depends, HTTPException
from fastapi import Path as FastAPIPath
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field, ValidationError

from ..auth import require_query_token
from ..config import settings
from ..db.deps import get_pool

log = logging.getLogger(__name__)

router = APIRouter(prefix="/vehicles", tags=["vehicles"])

_TYPES = {".png": "image/png", ".webp": "image/webp", ".jpg": "image/jpeg"}

# Everything is a fraction of the picture's width (x) or height (y).
Frac = Annotated[float, Field(ge=0, le=1)]
Ellipse = tuple[Frac, Frac, Frac, Frac]  # centre x, centre y, radius x, radius y
Point = tuple[Frac, Frac]


class PhotoWheel(BaseModel):
    tread: Ellipse
    rim: Ellipse


class PhotoLayout(BaseModel):
    # Which way the car points in the picture; it shows that side of the car.
    faces: Literal["left", "right"]
    front: PhotoWheel
    rear: PhotoWheel
    # Outline of what can be seen of the far front tire; empty = hidden.
    far_front: list[Point] = Field(default_factory=list, max_length=40)
    hood: Point


class PhotoLayoutOut(PhotoLayout):
    # Changes when either file does; the phone refetches the photo then.
    version: str


def _find(slug: str) -> tuple[Path, Path] | None:
    base = Path(settings.car_photos_dir)
    if not slug or Path(slug).name != slug:
        return None
    layout = base / f"{slug}.json"
    if not layout.is_file():
        return None
    for ext in _TYPES:
        photo = base / f"{slug}{ext}"
        if photo.is_file():
            return photo, layout
    return None


def _read_layout(slug: str) -> PhotoLayoutOut | None:
    found = _find(slug)
    if found is None:
        return None
    photo, layout = found
    raw = layout.read_bytes()
    try:
        parsed = PhotoLayout.model_validate(json.loads(raw))
    except (ValueError, ValidationError) as exc:
        log.warning("vehicle photo: %s is not a valid layout: %s", layout.name, exc)
        return None
    version = hashlib.sha256(photo.read_bytes() + raw).hexdigest()[:16]
    return PhotoLayoutOut(version=version, **parsed.model_dump())


async def _slug(pool: asyncpg.Pool, vehicle_id: UUID) -> str:
    slug = await pool.fetchval("SELECT slug FROM vehicles WHERE id = $1", vehicle_id)
    if slug is None:
        raise HTTPException(status_code=404, detail="vehicle not found")
    return slug


@router.get(
    "/{vehicle_id}/photo/layout",
    response_model=PhotoLayoutOut,
    dependencies=[Depends(require_query_token)],
)
async def get_photo_layout(
    vehicle_id: UUID = FastAPIPath(...), pool: asyncpg.Pool = Depends(get_pool)
) -> PhotoLayoutOut:
    out = await run_in_threadpool(_read_layout, await _slug(pool, vehicle_id))
    if out is None:
        raise HTTPException(status_code=404, detail="no photo for this vehicle")
    return out


@router.get("/{vehicle_id}/photo", dependencies=[Depends(require_query_token)])
async def get_photo(
    vehicle_id: UUID = FastAPIPath(...), pool: asyncpg.Pool = Depends(get_pool)
) -> FileResponse:
    found = await run_in_threadpool(_find, await _slug(pool, vehicle_id))
    if found is None:
        raise HTTPException(status_code=404, detail="no photo for this vehicle")
    return FileResponse(found[0], media_type=_TYPES[found[0].suffix])
