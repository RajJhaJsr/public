"""Local Docling adapter: canonical structure, table grids, explicit provenance, no remote URLs."""
import base64,hashlib,os,tempfile,pathlib,threading
from fastapi import FastAPI,HTTPException
from pydantic import BaseModel,Field
from docling.document_converter import DocumentConverter,PdfFormatOption
from docling.datamodel.base_models import InputFormat
from docling.datamodel.pipeline_options import PdfPipelineOptions

app=FastAPI(docs_url=None,redoc_url=None);lock=threading.BoundedSemaphore(1)
options=PdfPipelineOptions(artifacts_path=pathlib.Path(os.environ.get('DOCLING_ARTIFACTS_PATH','/models/docling')),enable_remote_services=False,allow_external_plugins=False)
converter=DocumentConverter(format_options={InputFormat.PDF:PdfFormatOption(pipeline_options=options)})
class Source(BaseModel):
 filename:str=Field(max_length=120,pattern=r'^[A-Za-z0-9._ -]+$')
 contentBase64:str=Field(max_length=14000000)
@app.get('/health')
def health():return {'status':'ready','mode':'local-docling'}
@app.post('/parse')
def parse(source:Source):
 if not lock.acquire(blocking=False):raise HTTPException(429,'PARSER_CAPACITY')
 try:
  data=base64.b64decode(source.contentBase64,validate=True)
  if len(data)>10485760 or '..' in source.filename:raise HTTPException(400,'SOURCE_LIMIT')
  suffix=pathlib.Path(source.filename).suffix.lower()
  if suffix not in ('.pdf','.docx'):raise HTTPException(400,'SOURCE_TYPE')
  with tempfile.TemporaryDirectory() as work:
   path=pathlib.Path(work)/('source'+suffix);path.write_bytes(data)
   result=converter.convert(path,max_num_pages=200,max_file_size=10485760)
   if str(result.status).split('.')[-1].lower()!='success':raise HTTPException(422,'PARTIAL_EXTRACTION_REQUIRES_REVIEW')
   doc=result.document;blocks=[];heading=[];findings=[]
   for item,level in doc.iterate_items():
    label=str(getattr(item,'label','')).split('.')[-1].lower()
    if label in ('section_header','title'):
     depth=max(1,int(getattr(item,'level',level or 1)));heading=heading[:depth-1]+[item.text];continue
    if label=='picture':raise HTTPException(422,'IMAGE_REQUIRES_MANUAL_SOURCE_REVIEW')
    if label in ('page_header','page_footer'):continue
    ref=str(item.self_ref);prov=getattr(item,'prov',[])
    location={'format':'PDF' if suffix=='.pdf' else 'DOCX','anchor':ref,'page':int(prov[0].page_no) if prov and suffix=='.pdf' else None,'lineStart':None,'lineEnd':None,'boundingBox':[]}
    if prov and hasattr(prov[0],'bbox'):
     box=prov[0].bbox;location['boundingBox']=[float(box.l),float(box.t),float(box.r),float(box.b)]
    if label=='table':
     table=item.data;grid=[['' for _ in range(table.num_cols)] for _ in range(table.num_rows)];header_rows=set()
     for cell in table.table_cells:
      if cell.column_header:header_rows.add(cell.start_row_offset_idx)
      for row in range(cell.start_row_offset_idx,cell.end_row_offset_idx):
       for col in range(cell.start_col_offset_idx,cell.end_col_offset_idx):grid[row][col]=cell.text
     if not header_rows:raise HTTPException(422,'TABLE_HEADERS_UNCERTAIN')
     headers=[' / '.join(grid[row][col] for row in sorted(header_rows)) for col in range(table.num_cols)]
     text='\n'.join(' | '.join(row) for row in grid);kind='TABLE';cells=grid
    else:
     text=getattr(item,'text','');kind='CODE' if label=='code' else 'LIST' if label=='list_item' else 'PARAGRAPH';cells=[];headers=[]
    if not text.strip():continue
    if suffix=='.pdf' and not prov:raise HTTPException(422,'MISSING_PAGE_PROVENANCE')
    blocks.append({'id':ref,'section':' / '.join(heading),'kind':kind,'text':text,'locator':location,'cells':cells,'headers':headers,'partition':'document'})
   if not blocks:raise HTTPException(422,'EMPTY_EXTRACTION')
   return {'parser':'docling','version':os.environ.get('DOCLING_VERSION','pinned-build'),'sourceHash':hashlib.sha256(data).hexdigest(),'blocks':blocks,'findings':findings,'pageCount':len(doc.pages)}
 except HTTPException:raise
 except Exception:raise HTTPException(422,'EXTRACTION_FAILED')
 finally:lock.release()
