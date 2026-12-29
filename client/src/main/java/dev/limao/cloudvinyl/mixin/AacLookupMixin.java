package dev.limao.cloudvinyl.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.limao.cloudvinyl.client.AacBits;
import net.sourceforge.jaad.aac.huffman.Huffman;
import net.sourceforge.jaad.aac.syntax.BitStream;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Only CloudVinyl passes an AacBits reader. Other mods and unfamiliar
 * decoder versions always retain JAAD's own lookup and bit consumption. */
@Mixin(value=Huffman.class,remap=false)
abstract class AacLookupMixin {
    @WrapOperation(method={"decodeScaleFactor","decodeSpectralData"},require=0,
        at=@At(value="INVOKE",target="Lnet/sourceforge/jaad/aac/huffman/Huffman;findOffset(Lnet/sourceforge/jaad/aac/syntax/BitStream;[[I)I"))
    private static int cloudvinyl$lookup(BitStream in,int[][] table,Operation<Integer> original) {
        if (in instanceof AacBits bits) {
            int row=bits.symbol(table);
            if (row>=0) return row;
        }
        return original.call(in,table);
    }
}
