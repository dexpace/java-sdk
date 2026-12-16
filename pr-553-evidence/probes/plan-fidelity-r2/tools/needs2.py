import re, json, sys
m = json.load(open('map-after.json')); com = m['commits']
order = (['S1/%d'%i for i in range(1,5)] + ['S2/%d'%i for i in range(1,8)] + ['S3/1'] + ['S4/%d'%i for i in range(1,16)]
 + ['S5/%d'%i for i in range(1,6)] + ['S6/R1','S6/T1','S6/A1','S6/A2','S6/L1','S6/L2','S6/F1','S6/F2'] + ['S6/J%d'%i for i in range(1,6)]
 + ['S7/%d'%i for i in range(1,7)] + ['S8/K1','S8/K2','S8/P1','S8/E1','S8/D1','S8/D2','S8/D3','S8/D4','S8/C1','S8/C2'] + ['S9/%d'%i for i in range(1,19)])
part = {'S6/R1':'R','S6/T1':'T','S6/A1':'A','S6/A2':'A','S6/L1':'L','S6/L2':'L','S6/F1':'F','S6/F2':'F',
        'S8/P1':'P','S8/E1':'E','S8/D1':'D','S8/D2':'D','S8/D3':'D','S8/D4':'D','S8/C1':'C','S8/C2':'C'}
idx = {c:i for i,c in enumerate(order)}
def norm(c):
    c = c.replace('S6/Retry (`part/s6-retry`)','S6/T1').replace('S6/Redirect (`part/s6-redirect`)','S6/R1').replace('S8/Paginators (`part/s8-paginators`)','S8/P1').replace('S8/SSE (`part/s8-sse`)','S8/E1')
    return c
feat = [
 (r'\b[Rr]etr(y|ies|ied)\b|backoff|Retry-After|\b503\b', 'S6/T1', 'retry'),
 (r'[Rr]edirect|\b30[1278]\b|\bhop\b|Location', 'S6/R1', 'redirect'),
 (r'[Aa]uthenticat|\b401\b|challenge|[Bb]earer|token', 'S6/A1', 'auth'),
 (r'Logging plugin|\blogs?\b|logged|log line', 'S6/L1', 'logging'),
 (r'Monitor', 'S7/1', 'monitor'),
 (r'\bevents?\b|CallStarted|AttemptStarted|EventSink', 'S4/11', 'events'),
 (r'propagat|MDC|diagnostic context|captured context', 'S4/10', 'propagation'),
 (r'\bfork|side call|side request|sideSender', 'S4/14', 'fork/side'),
 (r'secret|[Tt]rust|origin', 'S4/13', 'trust'),
 (r'requires|install|plugin id|requiresSdk', 'S4/12', 'install'),
 (r'sendAsync|asynchronous|async\b|executor|future', 'S4/9', 'async'),
 (r'allocation gate|same-run', 'S4/15', 'gate'),
 (r'OkHttp|JDK transport|java\.net\.http|contract', 'S5/2', 'transport'),
 (r'paginat|page', 'S8/P1', 'paginator'),
 (r'SSE|server-sent|event stream', 'S8/E1', 'sse'),
 (r'\bMono\b|\bFlux\b|\bFlow\b|coroutine|Reactor|Netty', 'S8/D1', 'adapters'),
 (r'tracing backend|OpenTelemetry', 'S7/5', 'otel'),
 (r'interceptor|\bhooks?\b|proceed', 'S4/8', 'engine'),
 (r'\bsend\b|a call\b|the call\b', 'S4/8', 'engine'),
]
rows = {}
for l in open('ledger-now.tsv'):
    f = l.rstrip('\n').split('\t'); rows[f[0]] = f
for i, f in rows.items():
    if f[1] in ('keep','delete'): continue
    t = f[3]
    k = t.find('onformance')
    conf = t[k:] if k >= 0 else ''
    c = norm(com[i][0])
    flags = []
    for rx, fc, name in feat:
        for where, txt in (('note', conf), ('text', t[:k] if k>=0 else t)):
            if re.search(rx, txt):
                if idx[fc] > idx[c] or (part.get(fc) and part.get(c) and part[fc] != part[c] and c.split('/')[0]==fc.split('/')[0]):
                    flags.append(f'{name}({where})>{fc}')
                break
    if flags: print(f'{i}\t{c}\t' + ' '.join(sorted(set(flags))))
