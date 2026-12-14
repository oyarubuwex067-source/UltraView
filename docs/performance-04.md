# 0.4.0 preview performance checks

Baseline 8710f7a (0.3.3 UI). Measurements below are host microbenchmarks. They exclude Android storage providers, WebView start-up and decoding a multi-gigabyte source on a phone.

| Test | 0.3.3 | 0.4.0 |
| --- | ---: | ---: |
| Restore until visible tiles fully loaded | 535 ms | 220 ms |
| PNG requests for the restored view | 31 | 29 |
| Trusted cache hit with mock provider | 1.003 ms | 0.763 ms |
| Sum sizes of 20,000 local test files | 46.94 ms | 23.38 ms |

## Method

- Chromium 158, Playwright, local intercepted asset requests, opaque 1600 × 1150 fixture from tests/deepzoom-seams/fixture.py. Viewport 650 × 450 CSS pixels at DPR 2. Center (840,530), zoom 1.4, rotation 0°. Alternate versions, discard one warm-up per version, median of 11. Measure from navigation until the requested zoom and OpenSeadragon getFullyLoaded(). The baseline restores immediately after the first drawn tile without simulating Android polling. This combines earlier restoration and larger tile batches. It does not isolate either change.
- Java 21 with the repository's cache test doubles. For the same 8 MiB local test file take the median of 151 cache hits after 30 warm-ups. Separately measure the size traversal of 20 directories with 1,000 one-byte files each, median of 11 after two warm-ups. The stub omits directory fsync. Access-time coalescing may make the displayed last-use time up to one minute older. Publication, source validation and durable checkpoints are unchanged.
- Run tests/deepzoom-cache/run.sh and tests/renderer/run.sh. Run SEAMS_FULL=1 bash tests/deepzoom-seams/run.sh to check 96 view combinations, 36 resize combinations, first-frame restoration and malformed saved state.

## Device comparison

Use the same source and the same saved view. In the performance menu record cold preprocessing separately from warm reopen. Compare first interactive tile, P95 frame time and peak PSS. Include a portrait-to-landscape fullscreen transition, a fast pan and a 1:1 check. PSS excludes the separate WebView renderer process. The preview does not promise faster first-time pyramid generation.
