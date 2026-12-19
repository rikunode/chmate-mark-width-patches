package app.markerwidth.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.*
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.*
import com.android.tools.smali.dexlib2.iface.reference.*

private const val VERSION = "0.8.10.226 dev"
private const val EXT = "Lapp/markerwidth/extension/"
private val STOCK = Compatibility(name="ChMate", packageName="jp.co.airfront.android.a2chMate",
    apkFileType=ApkFileType.APK, targets=listOf(AppTarget(version=VERSION,minSdk=23)), appIconColor=0x607D8B)
private val colors = setOf("resMarkedBackgroundColor", "resMark2BackgroundColor", "resReplyBackgroundColor")
private fun ref(i: Instruction?) = (i as? ReferenceInstruction)?.reference
private fun dpx(i: Instruction?) = (ref(i) as? MethodReference)?.let {
    it.definingClass == "Landroid/content/res/Resources;" && it.name == "getDimensionPixelSize" &&
        it.returnType == "I" && it.parameterTypes.map(CharSequence::toString) == listOf("I")
} == true
private fun Method.params() = parameterTypes.map(CharSequence::toString)
private data class Anchor(val owner: String, val method: Method, val position:Int, val width:Int, val field:FieldReference)

// Prove that the field is added to an offset, converted to float, and arrives as the
// RIGHT argument of Canvas.drawRect (never its left/top/bottom). A changed shape is
// a hard error before a host instruction is edited. No obfuscated class/field is pinned.
private fun drawRightFrom(ins:List<Instruction>, field:FieldReference):Boolean {
    val at=ins.indexOfFirst { it.opcode==Opcode.IGET && ref(it)==field }
    val width=(ins.getOrNull(at) as? TwoRegisterInstruction)?.registerA ?: return false
    val add=ins.getOrNull(at+1) ?: return false
    val sum=when(add.opcode) {
        Opcode.ADD_INT_2ADDR -> (add as TwoRegisterInstruction).let { if(it.registerB==width&&it.registerA!=width)it.registerA else -1 }
        Opcode.ADD_INT -> (add as ThreeRegisterInstruction).let { if((it.registerB==width) xor (it.registerC==width))it.registerA else -1 }
        else -> -1
    }
    if(sum<0)return false
    val convert=ins.getOrNull(at+2) as? TwoRegisterInstruction ?: return false
    if(convert.opcode!=Opcode.INT_TO_FLOAT || convert.registerB!=sum)return false
    val right=mutableSetOf(convert.registerA)
    for (i in ins.drop(at+3).take(24)) {
        val called=ref(i) as? MethodReference
        if(called!=null) {
            if(called.definingClass!="Landroid/graphics/Canvas;" || called.name!="drawRect" ||
              called.parameterTypes.map(CharSequence::toString)!=listOf("F","F","F","F","Landroid/graphics/Paint;"))return false
            val regs=when(i) {
                is RegisterRangeInstruction -> (i.startRegister until (i.startRegister+i.registerCount)).toList()
                is FiveRegisterInstruction -> listOf(i.registerC,i.registerD,i.registerE,i.registerF,i.registerG).take(i.registerCount)
                else -> return false
            }
            return regs.size==6 && regs[3] in right && listOf(regs[1],regs[2],regs[4]).none {it in right}
        }
        if(i is OffsetInstruction || !i.opcode.canContinue())return false
        if(i is OneRegisterInstruction && i.opcode.setsRegister()) {
            val carried=i is TwoRegisterInstruction && (i.opcode==Opcode.MOVE || i.opcode==Opcode.MOVE_FROM16 || i.opcode==Opcode.MOVE_16) && i.registerB in right
            right.remove(i.registerA)
            if(i.opcode.setsWideRegister())right.remove(i.registerA+1)
            if(carried)right.add(i.registerA)
        }
    }
    return false
}

private fun BytecodePatchContext.findWidth(): Anchor {
    val ownerTypes = getAllClassesWithString(colors.first()).filter { c ->
        c.methods.any { m -> val strings=m.implementation?.instructions?.mapNotNull { (ref(it) as? StringReference)?.string }?.toSet()
            strings?.containsAll(colors) == true }
    }
    val owner = ownerTypes.singleOrNull() ?: throw PatchException("Theme marker owners: ${ownerTypes.size} (expected 1); unchanged")
    val calls = owner.methods.filter { it.name=="<init>" }.flatMap { m ->
        val ins=m.implementation?.instructions?.toList().orEmpty()
        ins.mapIndexedNotNull { n,i -> if(dpx(i)) m to n else null }
    }
    val (m,n)=calls.singleOrNull() ?: throw PatchException("Dimension reads in theme constructors: ${calls.size} (expected 1); unchanged")
    check(m.params().firstOrNull()=="Landroid/content/Context;") { "Theme Context unavailable; unchanged" }
    val ins=m.implementation!!.instructions.toList()
    val move=ins.getOrNull(n+1); val put=ins.getOrNull(n+2); val f=ref(put) as? FieldReference
    val value=(move as? OneRegisterInstruction)?.registerA
    if(move?.opcode!=Opcode.MOVE_RESULT || value==null || put?.opcode!=Opcode.IPUT || (put as? TwoRegisterInstruction)?.registerA!=value ||
        f==null || f.definingClass!=owner.type || f.type!="I")
        throw PatchException("Dimension -> original integer field shape changed; unchanged")
    // Width has one writer and one reader. The reader must be the original View.onDraw
    // with an integer offset addition and a Canvas.drawRect. Fail if it becomes shared.
    var writers=0; val readers=mutableListOf<Method>(); var unexpected=false
    classDefForEach { c-> c.methods.forEach { method ->
        method.implementation?.instructions?.forEach { i ->
            if(ref(i)==f) when (i.opcode) { Opcode.IPUT->writers++; Opcode.IGET->readers.add(method); else->unexpected=true }
        }
    } }
    val draw=readers.singleOrNull(); val code=draw?.implementation?.instructions?.toList().orEmpty()
    if(writers!=1 || draw?.name!="onDraw" || draw.params()!=listOf("Landroid/graphics/Canvas;") || unexpected ||
        !drawRightFrom(code,f))
        throw PatchException("Width read/write/onDraw proof failed: writers=$writers readers=${readers.size}; unchanged")
    return Anchor(owner.type,m,n+2,value,f)
}

val markerWidthPatch = bytecodePatch(name="書き込み・返信マークの帯を太くする", description="レス左端の色帯だけを2～4倍にします。色・左端・本文位置は変更しません。") {
    compatibleWith(STOCK)
    extendWith("extensions/markerwidth.mpe")
    val factor by intOption(key="widthMultiplier", default=3, values=mapOf("2倍" to 2,"3倍" to 3,"4倍" to 4),
        title="左帯の太さ",description="元の幅に掛ける倍率。アプリ設定で個別に上書きできます。",required=true,validator={it in 2..4})
    execute {
        if(packageMetadata.versionName!=VERSION)throw PatchException("Unsupported ChMate version: ${packageMetadata.versionName}")
        val a=findWidth(); val m=mutableClassDefBy(a.owner).methods.single {it.name==a.method.name&&it.params()==a.method.params()}
        val n=factor ?: 3; require(n in 2..4)
        m.addInstructions(a.position, "invoke-static/range {v${a.width} .. v${a.width}}, ${EXT}Width;->scale$n(I)I\nmove-result v${a.width}")
        m.addInstructions(0,"invoke-static/range {p1 .. p1}, ${EXT}Width;->theme(Landroid/content/Context;)V")
        println("marker-width: candidates=1; previous=dimensionPx; after=dimensionPx * $n (app setting may override); unique write/read; no drawing/colour/resource edits")
        // A missing optional settings shape must not disable the independent width change.
        try { wireSettings() } catch (ignored: RuntimeException) {
            println("marker-width: optional settings unavailable; width remains enabled")
        }
    }
}
