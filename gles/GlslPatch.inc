// [CHOSEN, not recovered] Android port (docs/gles-backend.md): the OpenGL ES counterpart of Shaders.inc's
// patchMsl. Included by Shaders.inc in place of the Metal version when BF2_GFX_GLES is defined; the
// device calls it with the same arguments. The text is MojoShader's glsles3 output (Effect/NativeMojo.cpp).
//
//  - vertex: the Metal fix-up (D3D9 pixel centres, viewport clamp: xy = xy * bf2_fixup.zw + bf2_fixup.xy * w),
//    then the OpenGL conventions: y negated (every render target is stored top row first, as D3D9 addresses
//    it, so a sample at v = 0 reads the top) and D3D's 0..w clip depth moved to OpenGL's -w..w. Inputs
//    flagged in bf2_bgra (D3DDECLTYPE_D3DCOLOR, bytes B,G,R,A) are read with red and blue swapped.
//    Below vs_3_0 the colour outputs are saturated, as D3D9 clamps oD0/oD1. gl_Position is invariant.
//  - fragment: high float precision (Mali's mediump is 16-bit), the fog variant and D3DRS_ALPHATEST* as a
//    discard on the 8-bit colour-0 alpha (bf2_alpha = {func, ref}), as the Metal version does.
namespace glslpatch {
inline bool startsWithAt(const std::string& s, std::size_t at, const char* t) { return s.compare(at, std::strlen(t), t) == 0; }
// The position just after "void main()\n{" and the position of main's closing brace.
inline bool mainBody(const std::string& s, std::size_t& open, std::size_t& close) {
    const std::size_t m = s.find("void main()");
    if (m == std::string::npos) return false;
    open = s.find('{', m);
    close = s.rfind('}');
    if (open == std::string::npos || close == std::string::npos || close < open) return false;
    ++open;
    return true;
}
inline bool declared(const std::string& s, const std::string& name) {
    return s.find(" " + name + ";") != std::string::npos;
}
// texture2D(ps_sN, a) -> texture(ps_sN, a, bias): D3DSAMP_MIPMAPLODBIAS on every implicit-LOD sample.
inline void biasSamples(std::string& s, unsigned slot, float bias) {
    const std::string call = "texture2D(ps_s" + std::to_string(slot) + ",";
    char lit[48]; std::snprintf(lit, sizeof(lit), "%.9g", double(bias));
    for (std::size_t at = s.find(call); at != std::string::npos; at = s.find(call, at + 1)) {
        int depth = 0; std::size_t i = at + std::strlen("texture2D");
        for (; i < s.size(); ++i) {
            if (s[i] == '(') ++depth;
            else if (s[i] == ')' && --depth == 0) break;
        }
        if (i >= s.size()) return;
        s.insert(i, std::string(", ") + lit);
    }
}
// ps_1_x declares no sampler dimension: MojoShader types it 2D; a cube or volume texture bound to the
// slot retypes it and samples with three coordinates.
inline bool retype(std::string& s, unsigned slot, unsigned kind, std::string& error) {
    const std::string name = "ps_s" + std::to_string(slot);
    const std::string decl = "uniform sampler2D " + name + ";";
    const std::size_t d = s.find(decl);
    if (d == std::string::npos) { error = "ps_1_x sampler " + name + " declaration"; return false; }
    s.replace(d, decl.size(), std::string("uniform ") + (kind == 1 ? "samplerCube " : "highp sampler3D ") + name + ";");
    const std::string call = "texture2D(" + name + ",";
    for (std::size_t at = s.find(call); at != std::string::npos; at = s.find(call, at + 1)) {
        const std::size_t xy = s.find(".xy)", at);
        const std::size_t end = s.find(')', at);
        if (xy == std::string::npos || xy + 3 != end) { error = "ps_1_x sampler " + name + " coordinate"; return false; }
        s.replace(xy, 3, ".xyz");
    }
    return true;
}
} // namespace glslpatch

static bool patchMsl(const std::string& source,bool vertex,std::string& out,std::string& error,
                     const FragmentVariant* variant=nullptr,bool clampColors=false) {
    using namespace glslpatch;
    std::string s = source;
    if (s.compare(0, 15, "#version 300 es") != 0) { error = "not GLSL ES 3 shader text"; return false; }
    std::size_t open = 0, close = 0;
    if (!mainBody(s, open, close)) { error = "no main"; return false; }
    if (vertex) {
        // D3DCOLOR inputs: `in vec4 vs_vN;` becomes a global copied from the attribute, swizzled when flagged.
        std::string swaps;
        for (unsigned n = 0; n < 16; ++n) {
            const std::string decl = "in vec4 vs_v" + std::to_string(n) + ";";
            const std::size_t at = s.find(decl);
            if (at == std::string::npos) continue;
            s.replace(at, decl.size(), "in vec4 bf2_in" + std::to_string(n) + ";\nvec4 vs_v" + std::to_string(n) + ";");
            swaps += "\tvs_v" + std::to_string(n) + " = ((bf2_bgra >> " + std::to_string(n) + ") & 1) != 0 ? bf2_in" +
                     std::to_string(n) + ".zyxw : bf2_in" + std::to_string(n) + ";\n";
        }
        if (!mainBody(s, open, close)) { error = "no main"; return false; }
        std::string tail =
            "\tgl_Position.xy = gl_Position.xy * bf2_fixup.zw + bf2_fixup.xy * gl_Position.w;\n"
            "\tgl_Position.y = -gl_Position.y;\n"
            "\tgl_Position.z = gl_Position.z * 2.0 - gl_Position.w;\n";
        if (clampColors) for (const char* c : {"io_10_0", "io_10_1"})
            if (declared(s, c)) tail += std::string("\t") + c + " = clamp(" + c + ", 0.0, 1.0);\n";
        s.insert(close, tail);
        s.insert(open, "\n" + swaps);
        const std::size_t prec = s.find("precision highp float;");
        if (prec == std::string::npos) { error = "no vertex precision line"; return false; }
        s.insert(prec + std::strlen("precision highp float;"),
                 "\ninvariant gl_Position;\nuniform highp vec4 bf2_fixup;\nuniform highp int bf2_bgra;");
        out = s;
        return true;
    }
    // fragment
    for (const char* from : {"precision mediump float;", "precision lowp float;"}) {
        const std::size_t p = s.find(from);
        if (p != std::string::npos) s.replace(p, std::strlen(from), "precision highp float;");
    }
    if (variant) for (const auto& v : variant->samplers) if (!retype(s, v.first, v.second, error)) return false;
    if (variant) for (const auto& b : variant->bias) biasSamples(s, b.first, b.second);
    static bool flatReported = false;
    if (variant && variant->flat && !flatReported) {
        flatReported = true; // GLSL ES 3.0 needs matching interpolation on both stages: drawn smooth
        std::fprintf(stderr, "[GLES] D3DSHADE_FLAT drawn with smooth colours\n");
    }
    std::string extra = "\nuniform highp vec4 bf2_alpha;\nuniform highp vec4 bf2_factor;\nuniform highp vec4 bf2_fog[2];";
    std::string code;
    const bool color = declared(s, "_gl_FragData_0");
    const unsigned fog = variant ? variant->fog : 0;
    if (fog && color) {
        std::string factor = "0.0";
        if (fog == 1) {
            if (!declared(s, "io_11_0")) extra += "\nin highp vec4 io_11_0;";
            factor = "io_11_0.x";
        } else if (fog == 3) {
            factor = "(bf2_fog[1].x == 3.0 ? (bf2_fog[1].y - gl_FragCoord.z) * bf2_fog[1].z : "
                     "bf2_fog[1].x == 1.0 ? exp(-bf2_fog[1].w * gl_FragCoord.z) : "
                     "exp(-(bf2_fog[1].w * gl_FragCoord.z) * (bf2_fog[1].w * gl_FragCoord.z)))";
        }
        code += "\t_gl_FragData_0.rgb = mix(bf2_fog[0].rgb, _gl_FragData_0.rgb, clamp(float(" + factor + "), 0.0, 1.0));\n";
    }
    if (color)
        code += "\t{ int bf2_f = int(bf2_alpha.x); if (bf2_f != 0) {\n"
                "\t\tfloat bf2_a = floor(clamp(_gl_FragData_0.a, 0.0, 1.0) * 255.0 + 0.5), bf2_r = bf2_alpha.y; bool bf2_pass;\n"
                "\t\tswitch (bf2_f) { case 1: bf2_pass = false; break; case 2: bf2_pass = bf2_a < bf2_r; break;\n"
                "\t\tcase 3: bf2_pass = bf2_a == bf2_r; break; case 4: bf2_pass = bf2_a <= bf2_r; break;\n"
                "\t\tcase 5: bf2_pass = bf2_a > bf2_r; break; case 6: bf2_pass = bf2_a != bf2_r; break;\n"
                "\t\tcase 7: bf2_pass = bf2_a >= bf2_r; break; default: bf2_pass = true; break; }\n"
                "\t\tif (!bf2_pass) discard; } }\n";
    if (!mainBody(s, open, close)) { error = "no main"; return false; }
    s.insert(close, code);
    const std::size_t prec = s.find("precision highp float;");
    if (prec == std::string::npos) { error = "no fragment precision line"; return false; }
    s.insert(prec + std::strlen("precision highp float;"), extra);
    out = s;
    return true;
}
