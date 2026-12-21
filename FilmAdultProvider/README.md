# Film Adult Provider

CloudStream provider module for the public catalogue at https://m.film-adult.com/en/.

## Current implementation

- Catalogue card parsing from public HTML using Jsoup.
- Best-effort homepage pagination and common public search URL patterns.
- Movie detail metadata from public HTML and Open Graph metadata.
- Playback callback only for direct media URLs explicitly exposed in ordinary public HTML video/source elements.

## Important limitations

The upstream website could not be fetched from the build/research environment, so its live DOM selectors and search route have not yet been verified. The parser uses conservative generic selectors and must be tested against current site pages before calling this provider production-ready.

This provider does not bypass authentication, CAPTCHA, paywalls, DRM, token protections, or hidden/private APIs. It does not extract protected or obfuscated streams.

The site is age-restricted. Use only where lawful and only if you meet the legal age requirement in your location.
