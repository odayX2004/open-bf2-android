// [CHOSEN, not recovered] Android port (docs/gles-backend.md): the OpenGL ES counterpart of Shaders.inc's
// patchMsl. Included by Shaders.inc in place of the Metal version when BF2_GFX_GLES is defined; the
// device calls it with the same arguments. The text is MojoShader's glsles3 output (Effect/NativeMojo.cpp).
//
//  - vertex: the Metal fix-up (D3D9 pixel centres, viewport clamp: xy = xy * bf2_fixup.zw + bf2_fixup.xy * w),
//    then the OpenGL conventions: y negated (every render target is stored top row first, as D3D9 addresses
//    it, so a sample at v = 0 reads the top) and D3D's 0..w clip depth moved to OpenGL's -w..w. Inputs
//    flagged in bf2_bgra (D3DDECLTYPE_D3DCOLOR, bytes B,G,R,A) are read with red and blue swapped.
//    Below vs_3_0 the colour outputs are saturated, as D3D9 clamps oD0/oD1. gl_Position is invariant.
//    gl_PointSize is written (OpenGL ES leaves the size of a point undefined otherwise; D3D9's is 1).
//  - fragment: mediump float calculations; texture coordinates, depth inputs, integers and samplers stay highp.
//    The fog variant and D3DRS_ALPHATEST* become a discard on the 8-bit colour-0 alpha (bf2_alpha = {func, ref}).
//  - both: every temporary register starts at zero, and vertex outputs too. GLSL ES leaves a global
//    without an initialiser undefined when main starts (GLSL ES 3.00, 4.3) and MojoShader declares all
//    temporaries that way (`vec4 vs_r0;`); BF2's hand-written vertex programs write registers and
//    outputs a component at a time. Mesa starts them at zero, as D3D9 hardware does; Mali starts them
//    with whatever its registers held, which threw vertices of soldiers and vehicles (the skinned and
//    bundled meshes) across the screen: flickering, half a tank, a streak following it.
//  - both: high int and sampler precision. MojoShader declares `precision mediump int` and leaves
//    samplers at GLSL ES's default lowp, which on Mali returns 16-bit texels: float textures (the
//    shadow-map depths, the glow targets) lost their precision there.
namespace glslpatch {
// The position of the fragment/vertex default float precision declaration.
inline std::size_t floatPrecision(const std::string& s) {
    for (const char* precision : {"precision highp float;", "precision mediump float;", "precision lowp float;"}) {
        const std::size_t at = s.find(precision);
        if (at != std::string::npos) return at;
    }
    return std::string::npos;
}
// Every int and sampler type at high precision (see above), inserted after the float precision line.
inline void highPrecision(std::string& s) {
    for (std::size_t at = s.find("precision mediump int;"); at != std::string::npos; at = s.find("precision mediump int;", at))
        s.replace(at, std::strlen("precision mediump int;"), "precision highp int;");
    const std::size_t prec = floatPrecision(s);
    if (prec == std::string::npos) return;
    const std::size_t end = s.find(';', prec);
    if (end == std::string::npos) return;
    s.insert(end + 1,
             "\nprecision highp int;\nprecision highp sampler2D;\nprecision highp samplerCube;\nprecision highp sampler3D;");
}
inline void highPrecisionColorVaryings(std::string& s) {
    for (const char* declaration : {"mediump vec4 io_10_", "mediump float io_11_"}) {
        for (std::size_t at = s.find(declaration); at != std::string::npos; at = s.find(declaration, at + 1))
            s.replace(at, std::strlen("mediump"), "highp");
    }
}
// `vec4 vs_r0;` -> `vec4 vs_r0 = vec4(0.0);` for every register declared before main (vs_/ps_ names).
inline void zeroTemporaries(std::string& s) {
    const std::size_t end = s.find("void main()");
    if (end == std::string::npos) return;
    static const char* const kinds[][2] = {{"highp vec4 ", "vec4(0.0)"}, {"vec4 ", "vec4(0.0)"}, {"ivec4 ", "ivec4(0)"},
                                           {"bvec4 ", "bvec4(false)"}, {"float ", "0.0"}, {"int ", "0"}};
    std::string head;
    std::size_t at = 0;
    while (at < end) {
        std::size_t eol = s.find('\n', at);
        if (eol == std::string::npos || eol > end) eol = end;
        std::string line = s.substr(at, eol - at);
        for (const auto& k : kinds) {
            const std::size_t n = std::strlen(k[0]);
            if (line.compare(0, n, k[0]) != 0 || line.size() < n + 4 || line.back() != ';') continue;
            const std::string name = line.substr(n, line.size() - n - 1);
            if ((name.compare(0, 3, "vs_") == 0 || name.compare(0, 3, "ps_") == 0) && name.find_first_of(" =[") == std::string::npos)
                line = k[0] + name + " = " + k[1] + ";";
            break;
        }
        head += line;
        if (eol < end) head += '\n';
        at = eol + 1;
    }
    s = head + s.substr(end);
}
inline void highPrecisionTexcoords(std::string& s) {
    for (unsigned n = 0; n < 8; ++n) {
        const std::string declaration = "vec4 ps_t" + std::to_string(n) + ";";
        const std::size_t at = s.find(declaration);
        if (at != std::string::npos) s.replace(at, declaration.size(), "highp " + declaration);
    }
}
// Statements setting every `out highp vec4 io_N_M` of a vertex program to zero (see above).
inline std::string zeroOutputs(const std::string& s) {
    std::string code;
    for (const char* qualifier : {"out highp vec4 io_", "out mediump vec4 io_"}) {
        const std::string decl = qualifier;
        for (std::size_t at = s.find(decl); at != std::string::npos; at = s.find(decl, at + 1)) {
            const std::size_t name = at + decl.size() - 3, semi = s.find(';', at);
            if (semi == std::string::npos) break;
            code += "\t" + s.substr(name, semi - name) + " = vec4(0.0);\n";
        }
    }
    return code;
}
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
// A GLSL float literal (a bare "1" would be an int).
inline std::string glslFloat(float v) {
    char lit[48]; std::snprintf(lit, sizeof(lit), "%.9g", double(v));
    std::string s = lit;
    if (s.find_first_of(".eEni") == std::string::npos) s += ".0";
    return s;
}
// MojoShader's varying names (io_<D3DDECLUSAGE>_<index>) for the Metal user() names the device's
// fixed-function code uses: color0/1, texcoordN, fog (a scalar: `out highp float io_11_0`).
inline std::string varying(const std::string& user) {
    if (user == "fog") return "io_11_0";
    if (user.compare(0, 5, "color") == 0) return "io_10_" + user.substr(5);
    if (user.compare(0, 8, "texcoord") == 0) return "io_5_" + user.substr(8);
    return user;
}
// Whether a GLSL vertex program writes the varying (the MSL code checks for [[user(name)]]).
inline bool writes(const std::string& vs, const std::string& user) {
    if (user == "fog" && vs.find(" io_11_") != std::string::npos) return true; // any fog output (fogVarying)
    return declared(vs, varying(user));
}
// Fog outputs: MojoShader declares `out highp vec4 io_11_N` (vs_1_x oFog: N = the RASTOUT register;
// vs_3_0: the dcl_fog output register oN) and assigns it a scalar. The output becomes a float global
// copied to the scalar io_11_0 that pixel programs read.
inline bool fogVarying(std::string& s, std::string& tail, std::string& error) {
    std::size_t d = std::string::npos;
    for (std::size_t at = s.find("#define vs_o"); at != std::string::npos; at = s.find("#define vs_o", at + 1)) {
        const std::size_t eol = s.find('\n', at);
        if (s.substr(at, eol - at).find(" io_11_") != std::string::npos) { d = at; break; }
    }
    if (d == std::string::npos) return true;
    const std::size_t eol = s.find('\n', d);
    const std::size_t nameEnd = s.find(' ', d + 8);
    const std::string name = s.substr(d + 8, nameEnd - d - 8);   // vs_oFog or vs_oN
    const std::string var = s.substr(nameEnd + 1, eol - nameEnd - 1);
    std::size_t decl = std::string::npos, len = 0;
    for (const char* type : {"out highp vec4 ", "out highp float ", "out vec4 ", "out float "}) {
        const std::string line = type + var + ";";
        if ((decl = s.find(line)) != std::string::npos) { len = line.size(); break; }
    }
    if (decl == std::string::npos || decl > d) { error = "vs_oFog declaration"; return false; }
    s.replace(d, eol - d, "highp float " + name + " = 0.0;");
    s.replace(decl, len, "out highp float io_11_0;");
    for (std::size_t at = s.find(name + ".x = "); at != std::string::npos; at = s.find(name + ".x = ", at))
        s.erase(at + name.size(), 2);                              // a masked write of the scalar
    tail += "\tio_11_0 = " + name + ";\n";
    return true;
}
// vs_1_x loads a0 with mov: MojoShader assigns the float to `ivec4 vs_a0`. D3D9 floors it (Wine's SM1 mov).
// The floor allows for a rounding error just below a whole number. Bone indices arrive as
// D3DCOLORtoUBYTE4 (x * 255.001953, minus its fraction, times 3): exact on D3D9 hardware, where each
// instruction rounds, but a GLSL compiler may fuse the multiply into the subtraction (Mali does), and
// bone 1 then came out as 2.9999998, floored to register 2: every part but the first (a tank's hull)
// read a mixed-up matrix. The vs_2_0+ mova path rounds to nearest and never had the problem.
inline void addressLoads(std::string& s) {
    std::size_t at = 0;
    while ((at = s.find("\tvs_a0", at)) != std::string::npos) {
        const std::size_t eq = s.find(" = ", at), end = s.find(";\n", at);
        if (eq == std::string::npos || end == std::string::npos || eq > end) { at += 6; continue; }
        const std::string lhs = s.substr(at + 1, eq - at - 1), rhs = s.substr(eq + 3, end - eq - 3);
        if (rhs.compare(0, 4, "int(") == 0 || rhs.compare(0, 4, "ivec") == 0) { at = end; continue; }
        const std::size_t dot = lhs.find('.');
        const std::size_t n = dot == std::string::npos ? 4 : lhs.size() - dot - 1;
        const std::string conv = n == 1 ? "int" : "ivec" + std::to_string(n);
        const std::string line = "\t" + lhs + " = " + conv + "(floor(" + rhs + " + 0.001));\n";
        s.replace(at, end + 2 - at, line);
        at += line.size();
    }
}
// texture2D(ps_sN, a) -> texture(ps_sN, a, bias): D3DSAMP_MIPMAPLODBIAS on every implicit-LOD sample.
inline void biasSamples(std::string& s, unsigned slot, float bias) {
    const std::string call = "texture2D(ps_s" + std::to_string(slot) + ",";
    const std::string lit = glslFloat(bias);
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
    // sampler3D has no default precision in GLSL ES
    for (std::size_t at = s.find("uniform sampler3D "); at != std::string::npos; at = s.find("uniform sampler3D ", at))
        s.replace(at, 18, "uniform highp sampler3D ");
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
        std::string fogTail;
        if (!fogVarying(s, fogTail, error)) return false;
        highPrecisionColorVaryings(s);
        addressLoads(s);
        if (!mainBody(s, open, close)) { error = "no main"; return false; }
        std::string tail = fogTail +
            "\tgl_Position.xy = gl_Position.xy * bf2_fixup.zw + bf2_fixup.xy * gl_Position.w;\n"
            "\tgl_Position.y = -gl_Position.y;\n"
            "\tgl_Position.z = gl_Position.z * 2.0 - gl_Position.w;\n"
            "\tgl_PointSize = 1.0;\n";
        if (clampColors) for (const char* c : {"io_10_0", "io_10_1"})
            if (declared(s, c)) tail += std::string("\t") + c + " = clamp(" + c + ", 0.0, 1.0);\n";
        s.insert(close, tail);
        s.insert(open, "\n" + zeroOutputs(s) + swaps);
        const std::size_t prec = s.find("precision highp float;");
        if (prec == std::string::npos) { error = "no vertex precision line"; return false; }
        s.insert(prec + std::strlen("precision highp float;"),
                 "\ninvariant gl_Position;\nuniform highp vec4 bf2_fixup;\nuniform highp int bf2_bgra;");
        zeroTemporaries(s);
        highPrecision(s);
        out = s;
        return true;
    }
    // fragment
    for (const char* from : {"precision highp float;", "precision lowp float;"}) {
        const std::size_t p = s.find(from);
        if (p != std::string::npos) s.replace(p, std::strlen(from), "precision mediump float;");
    }
    highPrecisionColorVaryings(s);
    // ps_1_1-1_3: MojoShader copies TEXCOORDn into ps_tN with a global initialiser and never declares the
    // input; GLSL ES wants it declared and the copy made in main.
    std::string texCopies;
    for (unsigned n = 0; n < 8; ++n) {
        const std::string t = "ps_t" + std::to_string(n), io = "io_5_" + std::to_string(n);
        const std::string init = "vec4 " + t + " = " + io + ";";
        const std::size_t at = s.find(init);
        if (at == std::string::npos) continue;
        const bool input = s.find("in highp vec4 " + io + ";") != std::string::npos || s.find("in vec4 " + io + ";") != std::string::npos;
        s.replace(at, init.size(), (input ? std::string() : "in highp vec4 " + io + ";\n") + "vec4 " + t + ";");
        texCopies += "\t" + t + " = " + io + ";\n";
    }
    if (!texCopies.empty()) {
        if (!mainBody(s, open, close)) { error = "no main"; return false; }
        s.insert(open, "\n" + texCopies);
    }
    for (unsigned n = 0; n < 8; ++n) {
        const std::string t = "ps_t" + std::to_string(n), io = "io_5_" + std::to_string(n);
        const std::string alias = "#define " + t + " " + io + "\n";
        // ps_1_1-1_3 dependent reads (texm3x2pad...) also declare the input and alias the register to it:
        // the register is the writable copy made above, so the alias goes.
        if (s.find("vec4 " + t + ";") != std::string::npos) {
            const std::size_t a = s.find(alias);
            if (a != std::string::npos) s.erase(a, alias.size());
            continue;
        }
        // ps_1_4 reads t registers (texcrd/texld sources) without declaring them: the inputs, read-only.
        if (s.find(t) != std::string::npos && s.find(alias) == std::string::npos) {
            const bool input = s.find("in highp vec4 " + io + ";") != std::string::npos;
            const std::size_t prec = floatPrecision(s);
            if (prec == std::string::npos) { error = "no fragment precision line"; return false; }
            const std::size_t end = s.find(';', prec);
            s.insert(end + 1,
                     "\n" + (input ? std::string() : "in highp vec4 " + io + ";\n") + alias.substr(0, alias.size() - 1));
        }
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
            if (!declared(s, "io_11_0")) extra += "\nin highp float io_11_0;";
            factor = "io_11_0";
        } else if (fog == 3) {
            factor = "(bf2_fog[1].x == 3.0 ? (bf2_fog[1].y - gl_FragCoord.z) * bf2_fog[1].z : "
                     "bf2_fog[1].x == 1.0 ? exp(-bf2_fog[1].w * gl_FragCoord.z) : "
                     "exp(-(bf2_fog[1].w * gl_FragCoord.z) * (bf2_fog[1].w * gl_FragCoord.z)))";
        }
        code += "\t_gl_FragData_0.rgb = mix(bf2_fog[0].rgb, _gl_FragData_0.rgb, clamp(float(" + factor + "), 0.0, 1.0));\n";
    }
    if (color)
        code += "// BF2_ALPHA_TEST_BEGIN\n"
                "\t{ int bf2_f = int(bf2_alpha.x); if (bf2_f != 0) {\n"
                "\t\tfloat bf2_a = floor(clamp(_gl_FragData_0.a, 0.0, 1.0) * 255.0 + 0.5), bf2_r = bf2_alpha.y; bool bf2_pass;\n"
                "\t\tswitch (bf2_f) { case 1: bf2_pass = false; break; case 2: bf2_pass = bf2_a < bf2_r; break;\n"
                "\t\tcase 3: bf2_pass = bf2_a == bf2_r; break; case 4: bf2_pass = bf2_a <= bf2_r; break;\n"
                "\t\tcase 5: bf2_pass = bf2_a > bf2_r; break; case 6: bf2_pass = bf2_a != bf2_r; break;\n"
                "\t\tcase 7: bf2_pass = bf2_a >= bf2_r; break; default: bf2_pass = true; break; }\n"
                "\t\tif (!bf2_pass) discard; } }\n"
                "// BF2_ALPHA_TEST_END\n";
    if (!mainBody(s, open, close)) { error = "no main"; return false; }
    s.insert(close, code);
    const std::size_t prec = floatPrecision(s);
    if (prec == std::string::npos) { error = "no fragment precision line"; return false; }
    const std::size_t end = s.find(';', prec);
    s.insert(end + 1, extra);
    highPrecisionTexcoords(s);
    zeroTemporaries(s);
    highPrecision(s);
    out = s;
    return true;
}
