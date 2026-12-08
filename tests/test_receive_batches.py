import contextlib, io, pathlib, sys, unittest
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]/'tools'))
from receive_batches import summarize

class BatchDiagnosticsTest(unittest.TestCase):
    def test_only_recent_completed_file_receipts(self):
        def row(batch, **kw):return dict({'owner':'private-owner','batch':batch,'done':True,'created':990,'sha':'same','name':'private-filename','path':'/private/path'},**kw)
        state={'uploads':{'a':row('one'),'b':row('one'),'c':row('two'),'d':row('two',done=False),'e':row('two',created=1),'f':row('two',kind='text')},'devices':{'token':'secret'}}
        output=io.StringIO()
        with contextlib.redirect_stdout(output): batches=summarize(state,1,1000)
        self.assertEqual(sorted(len(x) for x in batches.values()),[1,2])
        text=output.getvalue(); self.assertIn('repeated content hashes 1',text)
        for private in ('private-owner','private-filename','/private/path','secret'): self.assertNotIn(private,text)
if __name__=='__main__':unittest.main()
