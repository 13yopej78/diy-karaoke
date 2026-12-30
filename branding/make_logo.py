import math
def fluffy(cx, cy, rx, ry, bumps, depth, rot=0, start=0):
    """Closed path of an ellipse with fluffy scallops."""
    pts=[]
    n=bumps
    d=""
    for i in range(n):
        a0=start+2*math.pi*i/n; a1=start+2*math.pi*(i+1)/n; am=(a0+a1)/2
        def P(a,s=1.0):
            x=cx+rx*s*math.cos(a); y=cy+ry*s*math.sin(a)
            if rot:
                r=math.radians(rot); dx,dy=x-cx,y-cy
                x=cx+dx*math.cos(r)-dy*math.sin(r); y=cy+dx*math.sin(r)+dy*math.cos(r)
            return x,y
        x0,y0=P(a0); x1,y1=P(a1); xm,ym=P(am,1+depth)
        if i==0: d+=f"M{x0:.1f},{y0:.1f} "
        d+=f"Q{xm:.1f},{ym:.1f} {x1:.1f},{y1:.1f} "
    return d+"Z"

O="#F49A3A"; OD="#D9741C"; ODD="#B45309"; CREAM="#FFE8C7"; PINK="#F9A8C0"; DARK="#5B2A0E"; MOUTH="#7A1F1F"
def cat(scale=1.0, tx=0, ty=0):
    g=[]
    g.append(f'<g transform="translate({tx},{ty}) scale({scale})">')
    # tail
    g.append(f'<path d="M370,420 C470,420 480,300 420,270 C460,320 430,380 360,385 Z" fill="{O}"/>')
    g.append(f'<path d="{fluffy(430,330,32,70,9,0.18,rot=25)}" fill="{O}"/>')
    g.append(f'<path d="M418,292 q20,8 26,26 M424,330 q16,6 18,24" stroke="{OD}" stroke-width="7" fill="none" stroke-linecap="round"/>')
    # body
    g.append(f'<path d="{fluffy(256,385,165,115,22,0.07)}" fill="{O}"/>')
    g.append(f'<path d="{fluffy(250,395,92,82,14,0.10)}" fill="{CREAM}"/>')
    # feet
    for fx in (180,320):
        g.append(f'<ellipse cx="{fx}" cy="478" rx="44" ry="24" fill="{CREAM}"/>')
        g.append(f'<path d="M{fx-14},468 v14 M{fx},466 v16 M{fx+14},468 v14" stroke="{OD}" stroke-width="4" stroke-linecap="round"/>')
    # ears (behind head)
    g.append(f'<path d="M144,122 Q150,40 220,94 Z" fill="{O}"/><path d="M160,110 Q166,66 204,96 Z" fill="{PINK}"/>')
    g.append(f'<path d="M356,122 Q350,40 280,94 Z" fill="{O}"/><path d="M340,110 Q334,66 296,96 Z" fill="{PINK}"/>')
    # head with big fluffy cheeks
    g.append(f'<path d="{fluffy(250,190,135,112,24,0.09)}" fill="{O}"/>')
    # forehead stripes
    g.append(f'<path d="M232,92 q4,22 0,40 M250,88 v44 M268,92 q-4,22 0,40" stroke="{OD}" stroke-width="8" fill="none" stroke-linecap="round"/>')
    # cheek stripes
    g.append(f'<path d="M126,178 q22,4 34,16 M124,206 q22,0 36,8 M374,178 q-22,4 -34,16 M376,206 q-22,0 -36,8" stroke="{OD}" stroke-width="7" fill="none" stroke-linecap="round"/>')
    # flat cream face / muzzle
    g.append(f'<path d="{fluffy(250,222,78,62,16,0.10)}" fill="{CREAM}"/>')
    # eyes squeezed shut (belting!)
    g.append(f'<path d="M178,160 q22,-26 48,4" stroke="{DARK}" stroke-width="11" fill="none" stroke-linecap="round"/>')
    g.append(f'<path d="M274,164 q26,-30 48,-4" stroke="{DARK}" stroke-width="11" fill="none" stroke-linecap="round"/>')
    g.append(f'<path d="M184,138 l20,8 M316,138 l-20,8" stroke="{ODD}" stroke-width="6" stroke-linecap="round"/>')
    # blush
    g.append(f'<ellipse cx="176" cy="200" rx="18" ry="10" fill="{PINK}" opacity="0.8"/><ellipse cx="324" cy="200" rx="18" ry="10" fill="{PINK}" opacity="0.8"/>')
    # nose (Persian: high, small)
    g.append(f'<path d="M240,182 h20 l-10,12 Z" fill="#E86A8A"/>')
    # wide open mouth
    g.append(f'<path d="M206,206 Q250,196 294,206 Q300,276 250,284 Q200,276 206,206 Z" fill="{MOUTH}"/>')
    g.append(f'<path d="M222,262 Q250,240 278,262 Q268,282 250,284 Q232,282 222,262 Z" fill="#F0607C"/>')
    g.append(f'<path d="M216,207 l6,16 l6,-15 Z M284,207 l-6,16 l-6,-15 Z" fill="#fff"/>')
    g.append(f'<path d="M206,206 Q250,196 294,206" stroke="{DARK}" stroke-width="5" fill="none" stroke-linecap="round"/>')
    # whiskers
    for y,dy in ((214,-10),(226,0),(238,12)):
        g.append(f'<path d="M190,{y} q-40,{dy/2} -78,{dy}" stroke="#FFF7EA" stroke-width="3" fill="none" stroke-linecap="round"/>')
        g.append(f'<path d="M310,{y} q40,{dy/2} 78,{dy}" stroke="#FFF7EA" stroke-width="3" fill="none" stroke-linecap="round"/>')
    # microphone (held up, head near mouth)
    g.append('<g transform="rotate(-28 300 330)">')
    g.append('<rect x="286" y="300" width="28" height="120" rx="12" fill="#2B2B33"/>')
    g.append('<rect x="282" y="296" width="36" height="16" rx="5" fill="#9CA3AF"/>')
    g.append('<circle cx="300" cy="272" r="34" fill="#D1D5DB"/>')
    g.append('<circle cx="300" cy="272" r="34" fill="none" stroke="#6B7280" stroke-width="4"/>')
    for k in range(-24,30,10):
        g.append(f'<line x1="{300+k}" y1="242" x2="{300+k}" y2="302" stroke="#9CA3AF" stroke-width="2.5"/>')
        g.append(f'<line x1="268" y1="{272+k}" x2="332" y2="{272+k}" stroke="#9CA3AF" stroke-width="2.5"/>')
    g.append('<circle cx="300" cy="272" r="34" fill="none" stroke="#4B5563" stroke-width="5"/>')
    g.append('</g>')
    # paws gripping the mic
    g.append(f'<ellipse cx="322" cy="360" rx="34" ry="28" fill="{CREAM}" transform="rotate(-28 322 360)"/>')
    g.append(f'<path d="M306,350 l8,10 M318,342 l8,10 M330,336 l8,10" stroke="{OD}" stroke-width="4" stroke-linecap="round"/>')
    g.append(f'<ellipse cx="356" cy="404" rx="30" ry="24" fill="{CREAM}" transform="rotate(-28 356 404)"/>')
    g.append(f'<path d="M344,396 l7,9 M356,390 l7,9" stroke="{OD}" stroke-width="4" stroke-linecap="round"/>')
    g.append('</g>')
    return "\n".join(g)

def shout(tx=0,ty=0,s=1.0):
    return f'''<g transform="translate({tx},{ty}) scale({s})" stroke="#FFD43B" stroke-width="12" stroke-linecap="round" fill="none">
<path d="M120,250 l-48,-10"/><path d="M118,290 l-52,16"/><path d="M128,212 l-38,-34"/>
</g>
<g transform="translate({tx},{ty}) scale({s})" fill="#FFD43B">
<circle cx="408" cy="128" r="16"/><rect x="418" y="64" width="9" height="66" rx="4"/><path d="M427,64 q30,10 26,40 q-6,-18 -26,-20 Z"/>
<circle cx="452" cy="200" r="12"/><rect x="460" y="150" width="7" height="52" rx="3"/>
</g>'''

def icon_svg(size=512):
    bg=f'<rect width="512" height="512" rx="112" fill="#5B21B6"/>'
    rays="".join(f'<path d="M256,256 L{256+400*math.cos(math.radians(a))},{256+400*math.sin(math.radians(a))} L{256+400*math.cos(math.radians(a+10))},{256+400*math.sin(math.radians(a+10))} Z" fill="#6D28D9"/>' for a in range(0,360,24))
    clip='<clipPath id="c"><rect width="512" height="512" rx="112"/></clipPath>'
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 512 512"><defs>{clip}</defs>
<g clip-path="url(#c)">{bg}{rays}{shout(0,0,1)}{cat(0.92, 18, 30)}</g></svg>'''

def banner_svg():
    # Android TV banner 320x180 (render at 2x = 640x360)
    rays="".join(f'<path d="M110,180 L{110+500*math.cos(math.radians(a))},{180+500*math.sin(math.radians(a))} L{110+500*math.cos(math.radians(a+9))},{180+500*math.sin(math.radians(a+9))} Z" fill="#6D28D9"/>' for a in range(0,360,22))
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="640" height="360" viewBox="0 0 640 360">
<rect width="640" height="360" fill="#5B21B6"/>{rays}
{cat(0.62, -10, 30)}
<text x="440" y="190" text-anchor="middle" font-family="Poppins" font-weight="700" font-size="88" fill="#FFD43B" stroke="#3B0764" stroke-width="10" paint-order="stroke">Meowke</text>
<text x="440" y="244" text-anchor="middle" font-family="Poppins" font-weight="500" font-size="26" fill="#FFFFFF">sing like nobody's purring</text>
</svg>'''

open("icon.svg","w").write(icon_svg())
open("banner.svg","w").write(banner_svg())
