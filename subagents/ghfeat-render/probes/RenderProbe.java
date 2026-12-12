import stirling.software.jpdfium.*;
import stirling.software.jpdfium.model.*;
import java.nio.file.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
public class RenderProbe {
  static String hex(int rgb){ return String.format("#%06X", rgb & 0xFFFFFF); }
  static void sample(String label, BufferedImage img){
    int[][] cells={{50,150},{150,150},{50,50},{150,50}};
    String[] names={"A","B","C","D"};
    System.out.print(label+" ");
    for(int i=0;i<4;i++){
      int px=cells[i][0], py=img.getHeight()-cells[i][1];
      if(px<0||py<0||px>=img.getWidth()||py>=img.getHeight()){ System.out.print(names[i]+"=OOB "); continue;}
      System.out.print(names[i]+"="+hex(img.getRGB(px,py))+" ");
    }
    System.out.println();
  }
  public static void main(String[] args) throws Exception {
    Path pdf=Path.of(args[0]); Path outDir=Path.of(args[1]);
    Files.createDirectories(outDir);
    String name=pdf.getFileName().toString().replace(".pdf","");
    try(PdfDocument doc=PdfDocument.open(pdf)){
      PdfPage page=doc.page(0);
      BufferedImage def=page.renderImage(72,false);
      BufferedImage annot=page.renderImage(72,false,RenderQuality.PRINT);
      BufferedImage transp=page.renderImage(72,true);
      // text extraction
      String txt="";
      try{ var ex=stirling.software.jpdfium.text.PdfTextExtractor.extractPage(doc,0); txt=String.valueOf(ex.chars()); }catch(Throwable e){ txt="EXTRACTFAIL:"+e; }
      System.out.println("FILE "+name+" size="+def.getWidth()+"x"+def.getHeight());
      sample("default",def); sample("print/annot",annot); sample("transparent",transp);
      System.out.println("text="+txt.replace("\n","|"));
      ImageIO.write(def,"png",outDir.resolve(name+"-jpdfium-default.png").toFile());
      ImageIO.write(annot,"png",outDir.resolve(name+"-jpdfium-print.png").toFile());
      page.close();
    }
  }
}
