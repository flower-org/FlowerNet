# PacketUi benchmark: phase2

Commit 19091ce665d844a63bfb20a407079fab1ae08c2e plus 12 changed files, OpenJDK 64-Bit Server VM 17.0.21.1+2, 8 cores, load average at start 2.89 3.59 4.45 5/1082 1179140, 3 runs per scenario (medians).

| Scenario | Achieved pps | Decision p50 ms | Decision p99 ms | Decision max ms | FX wait p99 ms | FX wait max ms | FX recovery ms | FX thread core | Decider core | Alloc B/packet incl. recovery | Peak heap MB | Retained heap MB | GC max pause ms | Accuracy |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| off-sustained | 2,000 | 0.170 | 2.0 | 8.3 | 70.9 | 97.0 | 40.4 | 0.085 | 0.137 | 4,476 | 63.3 | 25.2 | 5.0 | ok |
| off-burst | 7,999 | 0.156 | 67.7 | 77.9 | 45.3 | 65.9 | 30.9 | 0.085 | 0.238 | 4,189 | 67.4 | 25.2 | 8.0 | ok |
| off-max | 52,847 | 57.6 | 158 | 219 | 102 | 127 | 4.4 | 0.198 | 0.983 | 4,023 | 178 | 31.7 | 9.0 | ok |
| stats50-sustained | 2,000 | 0.172 | 3.8 | 57.8 | 102 | 136 | 25.1 | 0.300 | 0.135 | 18,662 | 80.4 | 27.5 | 58.0 | ok |
| raw50-sustained | 2,000 | 0.171 | 5.0 | 61.5 | 75.3 | 118 | 60.5 | 0.755 | 0.133 | 89,855 | 196 | 28.6 | 60.0 | ok |
| stats50-burst | 7,999 | 0.303 | 82.9 | 88.1 | 108 | 157 | 47.2 | 0.192 | 0.227 | 5,393 | 184 | 28.2 | 59.0 | ok |
| raw50-burst | 7,999 | 0.400 | 82.2 | 85.7 | 66.6 | 106 | 77.6 | 0.354 | 0.230 | 9,621 | 204 | 28.4 | 12.0 | ok |
| both50-sustained | 2,000 | 0.174 | 5.7 | 60.2 | 69.0 | 101 | 57.1 | 0.843 | 0.135 | 87,761 | 214 | 29.7 | 60.0 | ok |
| both50-burst | 7,997 | 1.0 | 115 | 121 | 99.3 | 138 | 140 | 0.385 | 0.251 | 8,783 | 199 | 30.3 | 11.0 | ok |
| both50-max | 41,131 | 70.8 | 177 | 316 | 218 | 272 | 126 | 0.728 | 0.955 | 5,979 | 281 | 35.2 | 59.0 | ok |
| both50-d2000-sustained | 2,000 | 0.175 | 5.2 | 15.8 | 126 | 178 | 78.9 | 0.707 | 0.140 | 62,727 | 208 | 29.8 | 11.0 | ok |
| both5000-sustained | 2,000 | 0.163 | 6.9 | 58.6 | 10,127 | 10,316 | 7,156 | 0.969 | 0.112 | 275,670 | 269 | 31.8 | 58.0 | ok |
| both50-d2000-burst | 7,999 | 1.4 | 170 | 175 | 157 | 218 | 223 | 0.325 | 0.249 | 7,560 | 224 | 30.7 | 13.0 | ok |
| both5000-burst | 7,998 | 0.157 | 130 | 135 | 8,494 | 8,594 | 7,632 | 0.959 | 0.238 | 81,710 | 328 | 32.0 | 60.0 | ok |
| both50-unique-sustained | 2,000 | 0.166 | 5.8 | 60.8 | 75.2 | 109 | 50.9 | 0.825 | 0.123 | 87,841 | 216 | 29.6 | 60.0 | ok |
| autoadd-repeated-sustained | 2,000 | 0.171 | 41.5 | 61.8 | 928 | 1,081 | 33.7 | 0.855 | 0.137 | 83,701 | 204 | 31.8 | 59.0 | ok |
| autoadd-repeated-burst | 7,999 | 1.4 | 288 | 291 | 1,204 | 1,274 | 83.2 | 0.443 | 0.254 | 9,157 | 229 | 31.8 | 14.0 | ok |
| autoadd-unique-sustained | 500 | 0.296 | 8.5 | 58.0 | 10,634 | 10,780 | 10,839 | 0.952 | 0.128 | 1,627,015 | 218 | 29.9 | 59.0 | ok |

FX wait: how long work posted to the JavaFX thread waited during the traffic (a probe every 10 ms).
FX recovery: once the last packet was answered, how long until the UI showed all of it and the JavaFX
queue had drained. Alloc B/packet incl. recovery: everything but the load generator allocated, through
recovery, per packet.
FX thread / decider core: share of one core. Heap figures leave out the benchmark's own arrays.
Retained heap: after a full GC once the queue drained. Full definitions: PacketUi/benchmark/README.md.
