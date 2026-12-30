# PacketUi benchmark: baseline-19091ce

Commit 19091ce665d844a63bfb20a407079fab1ae08c2e plus 3 changed files, OpenJDK 64-Bit Server VM 17.0.21.1+2, 8 cores, load average at start 9.33 8.93 5.47 7/1585 1157245, 3 runs per scenario (medians).

| Scenario | Achieved pps | Decision p50 ms | Decision p99 ms | Decision max ms | FX wait p99 ms | FX wait max ms | FX recovery ms | FX thread core | Decider core | Alloc B/packet incl. recovery | Peak heap MB | Retained heap MB | GC max pause ms | Accuracy |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| off-sustained | 2,000 | 0.174 | 3.5 | 13.6 | 138 | 163 | 117 | 0.096 | 0.152 | 5,809 | 71.1 | 24.7 | 4.0 | ok |
| off-burst | 7,996 | 0.204 | 81.1 | 87.6 | 413 | 428 | 73.9 | 0.263 | 0.277 | 5,984 | 150 | 24.7 | 7.0 | ok |
| off-max | 34,095 | 85.5 | 209 | 254 | 3,928 | 3,941 | 3,833 | 0.693 | 0.930 | 6,017 | 324 | 29.5 | 58.0 | ok |
| stats50-sustained | 2,000 | 0.177 | 4.1 | 15.4 | 135 | 166 | 33.4 | 0.342 | 0.171 | 14,105 | 185 | 27.5 | 10.0 | ok |
| raw50-sustained | 2,000 | 0.170 | 5.7 | 57.6 | 154 | 188 | 143 | 0.764 | 0.153 | 38,991 | 176 | 27.9 | 57.0 | ok |
| stats50-burst | 7,999 | 0.226 | 120 | 123 | 1,942 | 2,014 | 894 | 0.727 | 0.320 | 9,303 | 204 | 27.4 | 12.0 | ok |
| raw50-burst | 7,999 | 0.539 | 278 | 283 | 1,529 | 1,579 | 1,162 | 0.738 | 0.330 | 8,250 | 198 | 27.0 | 15.0 | ok |
| both50-sustained | 2,000 | 0.177 | 5.0 | 16.4 | 203 | 230 | 126 | 0.806 | 0.178 | 36,830 | 101 | 29.8 | 12.0 | ok |
| both50-burst | 7,999 | 0.291 | 234 | 238 | 4,346 | 4,401 | 4,459 | 0.865 | 0.336 | 10,498 | 227 | 28.6 | 28.0 | ok |
| both50-max | 26,779 | 109 | 254 | 295 | 32,852 | 33,105 | 33,277 | 0.800 | 0.936 | 10,011 | 469 | 33.3 | 90.0 | ok |
| both50-d2000-sustained | 2,000 | 0.177 | 5.3 | 34.2 | 231 | 255 | 104 | 0.892 | 0.183 | 36,604 | 190 | 30.9 | 13.0 | ok |
| both5000-sustained | 2,000 | 0.175 | 17.2 | 60.5 | 63,608 | 64,157 | 64,393 | 0.944 | 0.173 | 997,693 | 553 | 31.2 | 60.0 | ok |
| both50-d2000-burst | 8,000 | 0.640 | 319 | 324 | 5,117 | 5,164 | 5,244 | 0.855 | 0.353 | 10,587 | 236 | 29.2 | 59.0 | ok |
| both5000-burst | 8,000 | 0.278 | 346 | 351 | 123,666 | 123,756 | — | 0.927 | 0.341 | 562,680 | 560 | — | 60.0 | 3 not drained of 3 |
| both50-unique-sustained | 2,000 | 0.174 | 6.5 | 61.8 | 235 | 305 | 164 | 0.892 | 0.176 | 34,875 | 208 | 30.2 | 59.0 | ok |
| autoadd-repeated-sustained | 2,000 | 0.176 | 52.2 | 63.6 | 1,212 | 1,277 | 146 | 0.892 | 0.183 | 36,038 | 198 | 30.8 | 11.0 | ok |
| autoadd-repeated-burst | 7,999 | 2.5 | 483 | 490 | 6,318 | 6,384 | 6,486 | 0.862 | 0.362 | 11,299 | 246 | 29.9 | 62.0 | ok |
| autoadd-unique-sustained | 500 | 0.346 | 10.8 | 58.5 | 17,729 | 17,883 | 18,041 | 0.951 | 0.141 | 1,808,005 | 253 | 29.9 | 59.0 | ok |

FX wait: how long work posted to the JavaFX thread waited during the traffic (a probe every 10 ms).
FX recovery: once the last packet was answered, how long until the UI showed all of it and the JavaFX
queue had drained. Alloc B/packet incl. recovery: everything but the load generator allocated, through
recovery, per packet.
FX thread / decider core: share of one core. Heap figures leave out the benchmark's own arrays.
Retained heap: after a full GC once the queue drained. Full definitions: PacketUi/benchmark/README.md.
