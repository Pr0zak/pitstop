# A photo of the vehicle on the phone's Home screen

By default the phone draws the car itself. It can show a photo instead, kept only on your server. Pitstop ships no
photos: use one you are allowed to use.

Put two files in the backend's photos volume, named after the vehicle's slug:

- `/app/data/photos/cars/<slug>.png` (or `.webp`, `.jpg`): the car from the front corner, on a transparent background.
- `/app/data/photos/cars/<slug>.json`: where the wheels and the hood are in it.

```bash
docker exec pitstop-backend-1 mkdir -p /app/data/photos/cars
docker cp car.png  pitstop-backend-1:/app/data/photos/cars/<slug>.png
docker cp car.json pitstop-backend-1:/app/data/photos/cars/<slug>.json
```

Every number is a fraction of the picture's width (x) or height (y). An ellipse is centre x, centre y, radius x,
radius y.

```json
{
  "faces": "left",
  "front": {"tread": [0.52, 0.77, 0.075, 0.21], "rim": [0.54, 0.77, 0.055, 0.175]},
  "rear":  {"tread": [0.90, 0.73, 0.064, 0.19], "rim": [0.92, 0.73, 0.046, 0.150]},
  "far_front": [[0.07, 0.85], [0.13, 0.96], [0.21, 0.84]],
  "hood": [0.16, 0.35]
}
```

`faces` is the way the car points in the picture. `front` and `rear` are the two wheels on the side that shows.
`far_front` outlines the visible part of the other front tire; leave it out when it is hidden. A low tire is lit in
place, and the phone mirrors the picture when the low tire is on the side that doesn't show.

The phone picks up a new photo at Home's next refresh and keeps a copy for offline use. Remove the files to go back
to the drawn car.
