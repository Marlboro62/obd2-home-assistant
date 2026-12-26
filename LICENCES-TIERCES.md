# Code tiers

`BleLink.kt` (Bluetooth basse consommation) est adapté d'[OBD2 Reader](https://github.com/zakwakian/obd2-reader), sous licence MIT :

```
MIT License

Copyright (c) 2026 zakwakian

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

Les zones de danger sont calculées à partir de la [liste des radars fixes en France](https://www.data.gouv.fr/datasets/liste-des-radars-fixes-en-france) du ministère de l'Intérieur, sous [Licence Ouverte 2.0](https://www.etalab.gouv.fr/licence-ouverte-open-licence/).

Elles sont complétées par les lieux ajoutés ou modifiés depuis dans [OpenStreetMap](https://www.openstreetmap.org/copyright), © contributeurs OpenStreetMap, sous licence [ODbL](https://opendatacommons.org/licenses/odbl/1-0/). Le fichier `zones_osm.csv` en est un extrait, sous la même licence.

Les accidents, obstacles et travaux en direct viennent des [événements routiers du réseau national non concédé](https://www.data.gouv.fr/datasets/evenements-routiers-sur-le-reseau-routier-national-non-concede) (Bison Futé), sous Licence Ouverte 2.0.

Le fond de carte vient d'[OpenFreeMap](https://openfreemap.org/), © [OpenMapTiles](https://www.openmaptiles.org/), données © contributeurs OpenStreetMap, sous licence ODbL. Il est affiché par [MapLibre GL JS](https://github.com/maplibre/maplibre-gl-js) 6.23.1, sous licence [BSD 3-Clause](app/src/main/assets/carte/maplibre-LICENSE.txt). Les styles `jour.json` et `nuit.json` sont adaptés de Liberty et Fiord, des [styles d'OpenFreeMap](https://github.com/hyperknot/openfreemap-styles) (code BSD, dessin [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)) : commerces et bâtiments en relief retirés, noms en français. Les pictogrammes sont dessinés pour OBD2HA.

Le QR code est lu avec [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded) et [ZXing](https://github.com/zxing/zxing), sous licence [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0).
