import math,sys
C=54
def pt(r,d): a=math.radians(d); return f"{C+r*math.cos(a):.2f},{C+r*math.sin(a):.2f}"
def arc(r,a,b): return f"M{pt(r,a)} A{r},{r} 0 {1 if b-a>180 else 0},1 {pt(r,b)}"
def bar(x,h): return f"M{x},{C-h} L{x},{C+h}"
BARS=[(41.6,3.2),(47.8,7.6),(54,12.6),(60.2,7.6),(66.4,3.2)]
main=arc(27.5,-28,268)            # the open ring
dot=(C+27.5*math.cos(math.radians(-60)),C+27.5*math.sin(math.radians(-60)))
inner=[arc(20.5,150,210),arc(20.5,-30,30)]
def circ(x,y,r): return f"M{x-r:.2f},{y:.2f} a{r},{r} 0 1,0 {2*r},0 a{r},{r} 0 1,0 {-2*r},0"
def svg(shape="rx=26"):
    bars="".join(f'<path d="{bar(x,h)}" stroke="#F2FDFF" stroke-width="3.6" stroke-linecap="round"/>' for x,h in BARS)
    inn="".join(f'<path d="{d}" stroke="#4FD8FF" stroke-opacity=".45" stroke-width="1.6" stroke-linecap="round" fill="none"/>' for d in inner)
    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72" width="100%" height="100%"><defs>
<radialGradient id="b" cx="54" cy="54" r="58" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#0F4A66"/><stop offset=".55" stop-color="#08202F"/><stop offset="1" stop-color="#030B12"/></radialGradient>
<linearGradient id="r" x1="30" y1="30" x2="78" y2="82" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#9DF1FF"/><stop offset="1" stop-color="#1E9BE0"/></linearGradient></defs>
<rect x="0" y="0" width="108" height="108" fill="url(#b)"/><path d="{main}" stroke="url(#r)" stroke-width="5" stroke-linecap="round" fill="none"/>{inn}{bars}<path d="{circ(*dot,3.7)}" fill="#FFB547"/></svg>'''
H='<?xml version="1.0" encoding="utf-8"?>\n<vector xmlns:android="http://schemas.android.com/apk/res/android"%s android:width="%s" android:height="%s" android:viewportWidth="%s" android:viewportHeight="%s">\n'
def p(d,**k): return '    <path android:pathData="%s" %s />\n'%(d," ".join(f'android:{a}="{v}"' for a,v in k.items()))
def foreground(mono):
    aapt=' xmlns:aapt="http://schemas.android.com/aapt"'
    o=H%("" if mono else aapt,"108dp","108dp",108,108)
    if mono: o+=p(main,strokeColor="#FFFFFFFF",strokeWidth=5,strokeLineCap="round")
    else: o+=f'''    <path android:pathData="{main}" android:strokeWidth="5" android:strokeLineCap="round">
        <aapt:attr name="android:strokeColor"><gradient android:type="linear" android:startX="30" android:startY="30" android:endX="78" android:endY="82" android:startColor="#FF9DF1FF" android:endColor="#FF1E9BE0" /></aapt:attr>
    </path>
'''
    if not mono: o+="".join(p(d,strokeColor="#734FD8FF",strokeWidth=1.6,strokeLineCap="round") for d in inner)
    o+="".join(p(bar(x,h),strokeColor="#FFFFFFFF" if mono else "#FFF2FDFF",strokeWidth=3.6,strokeLineCap="round") for x,h in BARS)
    return o+p(circ(*dot,3.7),fillColor="#FFFFFFFF" if mono else "#FFFFB547")+"</vector>\n"
def background():
    return H%(' xmlns:aapt="http://schemas.android.com/aapt"',"108dp","108dp",108,108)+'''    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor"><gradient android:type="radial" android:centerX="54" android:centerY="54" android:gradientRadius="58">
            <item android:offset="0" android:color="#FF0F4A66" /><item android:offset="0.55" android:color="#FF08202F" /><item android:offset="1" android:color="#FF030B12" />
        </gradient></aapt:attr>
    </path>
</vector>
'''
def small():   # notifications and quick settings: the ring, the dot and three bars, filling the frame
    o=H%("","24dp","24dp",24,24)+'    <group android:scaleX="0.34" android:scaleY="0.34" android:translateX="-6.36" android:translateY="-6.36">\n'
    o+="  "+p(main,strokeColor="#FFFFFFFF",strokeWidth=6,strokeLineCap="round")
    for x,h in ((44,5),(54,12),(64,5)): o+="  "+p(bar(x,h),strokeColor="#FFFFFFFF",strokeWidth=6,strokeLineCap="round")
    return o+"  "+p(circ(*dot,4.4),fillColor="#FFFFFFFF")+"    </group>\n</vector>\n"
R=sys.argv[1]; O=sys.argv[2]; import os
for n,t in (("drawable/ic_launcher_foreground",foreground(False)),("drawable/ic_launcher_monochrome",foreground(True)),("drawable/ic_launcher_background",background()),("drawable/ic_agent",small()),
 ("mipmap-anydpi/ic_launcher",'<?xml version="1.0" encoding="utf-8"?>\n<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n    <background android:drawable="@drawable/ic_launcher_background" />\n    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n</adaptive-icon>\n')):
    os.makedirs(os.path.dirname(f"{R}/{n}.xml"),exist_ok=True); open(f"{R}/{n}.xml","w").write(t)
s=svg(); open(f"{O}/icon.svg","w").write(s.replace('width="100%" height="100%"','width="512" height="512"'))
box=lambda n,r:f'<div style="width:{n}px;height:{n}px;border-radius:{r};overflow:hidden;display:inline-block;margin:18px;vertical-align:middle">{s}</div>'
open(f"{O}/sheet.html","w").write('<body style="margin:0;background:#8b949c">'+box(360,"50%")+box(360,"24%")+box(96,"50%")+box(48,"50%")+box(28,"50%"))
