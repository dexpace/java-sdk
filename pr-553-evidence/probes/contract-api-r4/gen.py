import re,sys
design=open('/home/user/java-sdk/docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read().split('\n')
def block_after(heading):
    i=next(k for k,l in enumerate(design) if l.startswith(heading))
    s=next(k for k in range(i,len(design)) if design[k].startswith('```kotlin'))
    e=next(k for k in range(s+1,len(design)) if design[k].startswith('```'))
    return design[s+1:e]
b69=block_after('### 6.9 ')
ev=b69[b69.index('package org.dexpace.sdk.core.http.pipeline.events')+1:]
ev=ev[:next(k for k,l in enumerate(ev) if l.startswith('package '))]
out=['package org.dexpace.sdk.core.http.pipeline.events','','import org.dexpace.sdk.core.http.common.Headers',
     'import org.dexpace.sdk.core.http.request.Method','import java.time.Duration','']
payloads=[]
skip=False
for l in ev:
    m=re.match(r'public class (\w+) internal constructor',l)
    if m: payloads.append(m.group(1))
for l in ev:
    if 'public companion object { @JvmStatic public fun <T : Any> of(' in l:
        l=l.replace('EventDefinition<T> }','EventDefinition<T> = EventDefinition(name, payloadType) }'); out.append(l); continue
    if l.startswith('public object CoreEvents'):
        out.append('public object CoreEvents {'); skip=True
        for p in payloads:
            const=re.sub(r'(?<!^)([A-Z])',r'_\1',p).upper()
            out.append(f'    @JvmField public val {const}: EventDefinition<{p}> = EventDefinition.of("dexpace.{const.lower()}", {p}::class.java)')
        out.append('}'); continue
    if skip:
        if l.startswith('}'): skip=False
        continue
    out.append(l)
open('proj/core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/events/Events.kt','w').write('\n'.join(out)+'\n')
print(payloads)
# RedirectContext verbatim
b68=block_after('### 6.8 ')
s=next(k for k,l in enumerate(b68) if l.startswith('public class RedirectContext'))
e=next(k for k in range(s,len(b68)) if b68[k].startswith(')'))
rc='\n'.join(b68[s:e+1])
p='proj/core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/plugins/Plugins.kt'
src=open(p).read()
src=re.sub(r'public class RedirectContext internal constructor\([^\n]*\)\n',rc+'\n',src,count=1)
open(p,'w').write(src)
print(rc)
