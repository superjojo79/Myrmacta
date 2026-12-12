package be.myrmacta.infrastructure.signature.eid;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.contentstream.operator.OperatorProcessor;
import org.apache.pdfbox.contentstream.operator.graphics.BeginInlineImage;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;

/**
 * Rendu PDFBox dont chaque image peinte (XObject, image inline, motif, apparence, masque) est refusée avant
 * décodage si son raster dépasse {@link BlankZone#MAX_PIXELS}, et dont la durée est bornée (D-EID-RENDER-TIMEOUT). Un seul passage dans {@link PageDrawer#drawImage}
 * couvre ces sources, sans les énumérer à l'avance (TODO §164, D-EID-ZONE-BUDGET).
 */
final class BudgetedPdfRenderer extends PDFRenderer {

    private final Duration budget;

    BudgetedPdfRenderer(PDDocument document) {
        this(document, BlankZone.RENDER_BUDGET);
    }

    /** {@code budget} : durée maximale d'un rendu de page, comptée à partir de son premier opérateur. */
    BudgetedPdfRenderer(PDDocument document, Duration budget) {
        super(document);
        this.budget = budget;
    }

    @Override
    protected PageDrawer createPageDrawer(PageDrawerParameters parameters) throws IOException {
        return new BudgetedPageDrawer(parameters, System.nanoTime() + budget.toNanos());
    }

    private static final class BudgetedPageDrawer extends PageDrawer {

        private final long deadline;

        private BudgetedPageDrawer(PageDrawerParameters parameters, long deadline) throws IOException {
            super(parameters);
            this.deadline = deadline;
            addOperator(new InlineImageBudget(this));
        }

        /** Délai vérifié à chaque opérateur : un flux de contenu lourd ne garde pas le fil de la requête. */
        @Override
        protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            if (System.nanoTime() - deadline > 0) {
                throw BlankZone.TooLarge.timeout();
            }
            super.processOperator(operator, operands);
        }

        @Override
        public void drawImage(PDImage pdImage) throws IOException {
            BlankZone.refuseIfImageTooLarge(pdImage);
            super.drawImage(pdImage);
        }

        /** PDFBox journalise l'échec d'un opérateur et continue : un dépassement de budget doit sortir du rendu. */
        @Override
        protected void operatorException(Operator operator, List<COSBase> operands, IOException exception)
                throws IOException {
            if (exception instanceof BlankZone.TooLarge) {
                throw exception;
            }
            super.operatorException(operator, operands, exception);
        }
    }

    /**
     * L'opérateur {@code BI} construit l'image, et ce constructeur décode le JPEG, avant {@code drawImage}.
     * Le contrôle lit les octets bruts ; l'opérateur d'origine ne voit que ce qui tient dans le plafond.
     */
    private static final class InlineImageBudget extends OperatorProcessor {

        private final PageDrawer drawer;

        private InlineImageBudget(PageDrawer drawer) {
            super(drawer);
            this.drawer = drawer;
        }

        @Override
        public void process(Operator operator, List<COSBase> operands) throws IOException {
            byte[] data = operator.getImageData();
            COSDictionary parameters = operator.getImageParameters();
            if (data != null && parameters != null) {
                BlankZone.refuseInlineImage(parameters, data);
            }
            new BeginInlineImage(drawer).process(operator, operands);
        }

        @Override
        public String getName() {
            return "BI";
        }
    }
}
