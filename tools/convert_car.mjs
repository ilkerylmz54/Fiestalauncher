// GLB -> app/src/main/assets/car.bin. Kullanım: node convert_car.mjs model.glb car.bin <node_modules> hi|lo
import fs from 'fs'
const [,, src, dst, libs, q = 'hi'] = process.argv
const HI = q === 'hi', lib = libs + '/meshoptimizer/index.js'
const { MeshoptSimplifier: S } = await import(lib); await S.ready
const b = fs.readFileSync(src), jl = b.readUInt32LE(12), j = JSON.parse(b.subarray(20, 20 + jl)), bin = b.subarray(28 + jl)
const parent = {}
j.nodes.forEach((n, i) => (n.children || []).forEach(c => parent[c] = i))
const mul = (a, b) => { const o = Array(16).fill(0); for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) for (let k = 0; k < 4; k++) o[c*4+r] += a[k*4+r] * b[c*4+k]; return o }
const I = [1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1]
const acc = (i, C, n) => { const a = j.accessors[i], v = j.bufferViews[a.bufferView], st = v.byteStride || 4*n, o = new C(a.count*n)
  for (let k = 0; k < a.count; k++) for (let c = 0; c < n; c++) { const p = (v.byteOffset||0) + (a.byteOffset||0) + k*st + c*4; o[k*n+c] = C === Uint32Array ? bin.readUInt32LE(p) : bin.readFloatLE(p) } return o }

// Fiesta Mk5/Mk6 materyal renkleri: [r, g, b, parlaklık, alfa, metal, hata payı(m)]
const L = {
  carpaint:    [.94, .95, .97, .90, 1, .22, .0006], // Çok Açık Parlak Gümüş Gri
  windowglass: [.01, .015, .02, .6, 1, 0, .0003],
  tire:        [.03, .03, .035, .15, 1, 0, .003],
  rim:         [.75, .77, .80, 1.0, 1, .45, .002],
  black:       [.04, .04, .045, .45, 1, 0, .003],
  detail:      [.55, .57, .60, .85, 1, .15, .003],
}

const mapMat = (name) => {
  if (!name) return 'detail'
  if (name === 'COLIDER__0') return 'SKIP'
  if (name === 'primary') return 'carpaint'
  if (name === 'glass') return 'windowglass'
  if (name.startsWith('teker')) return 'tire'
  if (name === 'i.003') return 'black'
  if (name === 'material') return 'rim'
  if (name === 'material_9') return 'detail'
  return 'detail'
}

const groups = {}; let before = 0
j.nodes.forEach((n, ni) => { if (n.mesh == null) return
  let m = I; for (let k = ni; k != null; k = parent[k]) m = mul(j.nodes[k].matrix || I, m)
  for (const p of j.meshes[n.mesh].primitives) {
    if (p.indices == null || p.attributes.POSITION == null) continue
    const rawName = p.material != null ? j.materials[p.material].name : ''
    const name = mapMat(rawName)
    if (name === 'SKIP') { before += j.accessors[p.indices].count/3; continue }
    const P = acc(p.attributes.POSITION, Float32Array, 3)
    const N = p.attributes.NORMAL != null ? acc(p.attributes.NORMAL, Float32Array, 3) : new Float32Array(P.length)
    const X = acc(p.indices, Uint32Array, 1); before += X.length/3
    const tf = (a, k, w) => { const x=a[k],y=a[k+1],z=a[k+2]; const r=[0,1,2].map(i=>m[i]*x+m[4+i]*y+m[8+i]*z+w*m[12+i]); return [r[2], r[1], -r[0]] }
    const pp = [], nn = []; let lo=[9,9,9], hi=[-9,-9,-9]
    for (let k = 0; k < P.length; k += 3) { const q = tf(P,k,1), r = tf(N,k,0), l = Math.hypot(...r)||1; pp.push(q); nn.push(r.map(v=>v/l)); q.forEach((v,i)=>{lo[i]=Math.min(lo[i],v);hi[i]=Math.max(hi[i],v)}) }
    const wheel = name === 'tire' || (lo[2]*hi[2] > 0 && Math.abs(lo[2]) > .5 && hi[1] < .75 && hi[0]-lo[0] < .75) ? (lo[0] > 0 ? 1 : 2) : 0
    const light = 0
    const g = groups[[name,wheel,light]] ||= { name, wheel, light, map:new Map(), p:[], n:[], x:[] }
    const id = pp.map((q,k) => { const soft = ['tire','black'].includes(name); const key = q.map(v=>v.toFixed(soft?3:4)).join()+(soft?'':nn[k].map(v=>v.toFixed(1)).join()); let i = g.map.get(key); if (i==null) { i=g.p.length/3; g.map.set(key,i); g.p.push(...q); g.n.push(0,0,0) } for (let q2=0;q2<3;q2++) g.n[i*3+q2]+=nn[k][q2]; return i })
    for (let k = 0; k < X.length; k += 3) { const t=[id[X[k]],id[X[k+1]],id[X[k+2]]]; if (t[0]!==t[1]&&t[1]!==t[2]&&t[0]!==t[2]) g.x.push(...t) }
  }
})
for (const g of Object.values(groups)) for (let i=0;i<g.n.length;i+=3) { const l=Math.hypot(g.n[i],g.n[i+1],g.n[i+2])||1; for(let q=0;q<3;q++) g.n[i+q]/=l }

const THREE = await import(libs + '/three/build/three.module.js')
const { MeshBVH } = await import(libs + '/three-mesh-bvh/build/index.module.js')
let bvh
const dirs = Array.from({length:40}, (_,i) => { const z=1-(i+.5)/40, a=i*2.39996, s=Math.sqrt(1-z); return [s*Math.cos(a), s*Math.sin(a), Math.sqrt(z)] })
const ray = new THREE.Ray(), nv = new THREE.Vector3(), tv = new THREE.Vector3(), bv = new THREE.Vector3()
const ao = (p, n, s) => { nv.set(n[s*3],n[s*3+1],n[s*3+2]); const up=Math.abs(nv.y)>.9; tv.set(up?1:0, up?0:1, 0).cross(nv).normalize(); bv.crossVectors(nv,tv)
  let o = 0; for (const d of dirs) { ray.origin.set(p[s*3],p[s*3+1],p[s*3+2]).addScaledVector(nv,.006); ray.direction.set(0,0,0).addScaledVector(tv,d[0]).addScaledVector(bv,d[1]).addScaledVector(nv,d[2])
    const h = bvh.raycastFirst(ray, THREE.DoubleSide, 0, .7); let k = h ? 1-h.distance/.7*.6 : 0
    if (ray.direction.y < 0) { const g = -ray.origin.y/ray.direction.y; if (g < .9) k = Math.max(k, .75*(1-g/.9)) } o += k }
  return Math.max(0, 1 - o/dirs.length) }

const chunks = [], done = []; let after = 0, box=[9,9,9,-9,-9,-9]
for (const g of Object.values(groups)) { const c = L[g.name]
  const p = new Float32Array(g.p), n = new Float32Array(g.n), x = new Uint32Array(g.x)
  const err = HI ? c[6]*.4 : c[6], cap = HI ? 5 : 1
  let [r] = S.simplifyWithAttributes(x, p, 3, n, 3, ['carpaint','windowglass'].includes(g.name) ? [.05,.05,.05] : [.004,.004,.004], null, 0, err, ['ErrorAbsolute','Prune'])
  if (!['carpaint','windowglass'].includes(g.name) && r.length > 24000*cap) [r] = S.simplify(x, p, 3, 0, HI ? .0015 : .005, ['ErrorAbsolute','Prune'])
  if (!['carpaint','windowglass'].includes(g.name) && r.length > 60000*cap) [r] = S.simplifySloppy(r, p, 3, null, 48000*cap, .02)
  console.log(g.name.padEnd(12), 'teker', g.wheel, 'ışık', g.light, x.length/3, '->', r.length/3); after += r.length/3
  done.push({ g, c, p, n, r }) }

{ const occ = []; for (const d of done) if (d.c[4] === 1) for (const i of d.r) occ.push(d.p[i*3], d.p[i*3+1], d.p[i*3+2])
  const geo = new THREE.BufferGeometry(); geo.setAttribute('position', new THREE.BufferAttribute(new Float32Array(occ), 3)); bvh = new MeshBVH(geo) }

for (const { g, c, p, n, r } of done) {
  const blend = c[4] < 1 ? 1 : 0; const u8 = v => Math.max(0,Math.min(255,Math.round(v)))
  let ch, remap
  const fresh = () => { ch = chunks.find(q=>q.blend===blend && q.v.length < 60000) ; if (!ch) chunks.push(ch={blend,v:[],x:[]}); remap = new Map() }
  fresh()
  for (let k = 0; k < r.length; k += 3) { if (ch.v.length > 65000) fresh()
    for (let q = 0; q < 3; q++) { const s = r[k+q]; let d = remap.get(s)
      if (d == null) { d = ch.v.length; remap.set(s,d); const o = Buffer.alloc(20)
        for (let i=0;i<3;i++) { const v=p[s*3+i]; box[i]=Math.min(box[i],v); box[i+3]=Math.max(box[i+3],v); o.writeInt16LE(Math.round(v*12000),i*2); o.writeInt8(Math.round(n[s*3+i]*127),8+i) }
        o.writeInt8(Math.round(ao(p,n,s)*127), 11)
        o.set([u8(c[0]*255),u8(c[1]*255),u8(c[2]*255),u8(c[3]*127),u8(c[4]*255),g.light,g.wheel,c[5]*255],12); ch.v.push(o) }
      ch.x.push(d) } } }

chunks.sort((a,b)=>a.blend-b.blend)
const u32 = (...a) => { const o = Buffer.alloc(a.length*4); a.forEach((v,i)=>o.writeUInt32LE(v,i*4)); return o }
const out = [u32(chunks.length)]
for (const c of chunks) { const x = Buffer.alloc(Math.ceil(c.x.length/2)*4); c.x.forEach((v,i)=>x.writeUInt16LE(v,i*2)); out.push(u32(c.blend,c.v.length,c.x.length),...c.v,x) }
const o = Buffer.concat(out); fs.writeFileSync(dst,o)
console.log(before,'->',after,'üçgen', (o.length/1e6).toFixed(2),'MB', 'parça',chunks.map(c=>[c.blend,c.v.length]), 'kutu', box.map(v=>v.toFixed(2)).join(' '))
