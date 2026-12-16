import sys, textwrap
f='/home/user/java-sdk/docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md'
a,b=int(sys.argv[1]),int(sys.argv[2])
lines=open(f,encoding='utf-8').read().split('\n')
seg=lines[a-1:b]
old='\n'.join(seg)
new=textwrap.fill(' '.join(seg),width=120,break_long_words=False,break_on_hyphens=False)
open('/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r2/old.txt','w').write(old)
open('/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r2/new.txt','w').write(new)
print(old); print('=====>'); print(new)
